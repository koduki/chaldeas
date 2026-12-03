package chaldeas.adapters;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.structurizr.Workspace;
import com.structurizr.dsl.StructurizrDslParser;
import com.structurizr.dsl.StructurizrDslParserException;
import com.structurizr.inspection.DefaultInspector;
import com.structurizr.inspection.Violation;
import com.structurizr.model.Component;
import com.structurizr.model.Container;
import com.structurizr.model.ContainerInstance;
import com.structurizr.model.DeploymentNode;
import com.structurizr.model.Element;
import com.structurizr.model.InfrastructureNode;
import com.structurizr.model.Person;
import com.structurizr.model.Relationship;
import com.structurizr.model.SoftwareSystem;
import com.structurizr.model.SoftwareSystemInstance;
import com.structurizr.util.WorkspaceUtils;
import com.structurizr.view.ComponentView;
import com.structurizr.view.ContainerView;
import com.structurizr.view.DeploymentView;
import com.structurizr.view.DynamicView;
import com.structurizr.view.ElementStyle;
import com.structurizr.view.ElementView;
import com.structurizr.view.ModelView;
import com.structurizr.view.RelationshipView;
import com.structurizr.view.SystemContextView;
import com.structurizr.view.SystemLandscapeView;
import com.structurizr.view.Vertex;
import com.structurizr.view.ViewSet;

import java.io.File;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Trusted host adapter wrapping official Structurizr libraries
 * ({@code structurizr-dsl}, {@code structurizr-core}, {@code structurizr-client}, {@code structurizr-inspection}).
 *
 * Exposes static String/primitive methods callable from NGJ {@code :core} via {@code @java_adapter}.
 */
public final class StructurizrBridge {

    private static final ObjectMapper MAPPER = new ObjectMapper()
        .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true);

    private StructurizrBridge() {}

    /**
     * Parses an in-memory Structurizr DSL string (resolving relative {@code !include} from {@code dslFilePath}),
     * merges layout metadata from {@code existingWorkspaceJson} (if non-null/non-blank), runs official
     * {@code DefaultInspector}, and returns a normalized JSON payload matching NGJ's {@code RawWorkspaceSnapshot}.
     */
    public static String parseDslAndMergeLayout(
        String dslContent,
        String existingWorkspaceJson,
        String dslFilePath
    ) throws Exception {
        Workspace workspace = parseDsl(dslContent, dslFilePath);
        ThemeCacheResolver.resolveThemes(workspace, dslFilePath);
        Workspace existing = parseExistingJson(existingWorkspaceJson);

        Map<String, Set<String>> manualElementIdsByView = new HashMap<>();
        if (existing != null) {
            workspace.getViews().copyLayoutInformationFrom(existing.getViews());
            applyCanonicalFallbackLayout(workspace, existing, manualElementIdsByView);
        }

        List<Map<String, Object>> violations = runInspections(workspace);
        Map<String, Object> snapshot = buildSnapshotMap(workspace, manualElementIdsByView, violations);
        return MAPPER.writeValueAsString(snapshot);
    }

    /**
     * Applies manual element positions and edge vertices from {@code layoutUpdateJson} onto the parsed workspace
     * (preserving existing layout for all other views) and returns a Structurizr-compatible pretty-printed
     * {@code workspace.json} string. Does not modify {@code workspace.dsl}.
     */
    public static String applyLayoutUpdate(
        String dslContent,
        String existingWorkspaceJson,
        String dslFilePath,
        String layoutUpdateJson
    ) throws Exception {
        Workspace workspace = parseDsl(dslContent, dslFilePath);
        Workspace existing = parseExistingJson(existingWorkspaceJson);
        if (existing != null) {
            workspace.getViews().copyLayoutInformationFrom(existing.getViews());
            applyCanonicalFallbackLayout(workspace, existing, new HashMap<>());
        }

        JsonNode root = MAPPER.readTree(layoutUpdateJson);
        String viewKey = root.path("viewKey").asText("");
        if (viewKey.isBlank()) {
            throw new IllegalArgumentException("layoutUpdateJson missing non-empty viewKey");
        }

        ModelView targetView = findViewByKey(workspace.getViews(), viewKey);
        if (targetView == null) {
            throw new IllegalArgumentException("View not found in workspace: " + viewKey);
        }

        targetView.disableAutomaticLayout();

        Map<String, int[]> nodePosUpdates = new HashMap<>();
        JsonNode nodesArr = root.path("nodes");
        if (nodesArr.isArray()) {
            for (JsonNode n : nodesArr) {
                String id = n.path("id").asText("");
                if (!id.isBlank()) {
                    int x = (int) Math.round(n.path("x").asDouble(0.0));
                    int y = (int) Math.round(n.path("y").asDouble(0.0));
                    nodePosUpdates.put(id, new int[]{x, y});
                }
            }
        }

        for (ElementView ev : targetView.getElements()) {
            int[] pos = nodePosUpdates.get(ev.getId());
            if (pos != null) {
                ev.setX(pos[0]);
                ev.setY(pos[1]);
            }
        }

        Map<String, List<Vertex>> edgeVertexUpdates = new HashMap<>();
        JsonNode edgesArr = root.path("edges");
        if (edgesArr.isArray()) {
            for (JsonNode e : edgesArr) {
                String id = e.path("id").asText("");
                if (!id.isBlank() && e.path("vertices").isArray()) {
                    List<Vertex> vertices = new ArrayList<>();
                    for (JsonNode v : e.path("vertices")) {
                        vertices.add(new Vertex(
                            (int) Math.round(v.path("x").asDouble(0.0)),
                            (int) Math.round(v.path("y").asDouble(0.0))
                        ));
                    }
                    edgeVertexUpdates.put(id, vertices);
                }
            }
        }

        if (!edgeVertexUpdates.isEmpty()) {
            for (RelationshipView rv : targetView.getRelationships()) {
                List<Vertex> verts = edgeVertexUpdates.get(rv.getId());
                if (verts != null) {
                    rv.setVertices(verts);
                }
            }
        }

        return WorkspaceUtils.toJson(workspace, true);
    }

    /**
     * Resets manual positions and edge vertices for {@code viewKey}, re-enabling automatic layout for that view,
     * while keeping manual layouts of all other views intact.
     */
    public static String resetViewLayout(
        String dslContent,
        String existingWorkspaceJson,
        String dslFilePath,
        String viewKey
    ) throws Exception {
        Workspace workspace = parseDsl(dslContent, dslFilePath);
        Workspace existing = parseExistingJson(existingWorkspaceJson);
        if (existing != null) {
            workspace.getViews().copyLayoutInformationFrom(existing.getViews());
            applyCanonicalFallbackLayout(workspace, existing, new HashMap<>());
        }

        ModelView targetView = findViewByKey(workspace.getViews(), viewKey);
        if (targetView == null) {
            throw new IllegalArgumentException("View not found in workspace: " + viewKey);
        }

        for (ElementView ev : targetView.getElements()) {
            ev.setX(0);
            ev.setY(0);
        }
        for (RelationshipView rv : targetView.getRelationships()) {
            rv.setVertices(List.of());
        }
        targetView.enableAutomaticLayout();

        return WorkspaceUtils.toJson(workspace, true);
    }

    private static Workspace parseDsl(String dslContent, String dslFilePath) throws StructurizrDslParserException {
        if (dslContent == null || dslContent.isBlank()) {
            throw new IllegalArgumentException("DSL content must not be empty");
        }
        StructurizrDslParser parser = new StructurizrDslParser();
        if (dslFilePath != null && !dslFilePath.isBlank()) {
            File file = Path.of(dslFilePath).toAbsolutePath().normalize().toFile();
            parser.parse(dslContent, file);
        } else {
            parser.parse(dslContent);
        }
        Workspace ws = parser.getWorkspace();
        if (ws == null) {
            throw new IllegalStateException("DSL parser returned an empty workspace");
        }
        return ws;
    }

    private static Workspace parseExistingJson(String existingWorkspaceJson) {
        if (existingWorkspaceJson == null || existingWorkspaceJson.isBlank()) {
            return null;
        }
        try {
            return WorkspaceUtils.fromJson(existingWorkspaceJson);
        } catch (Exception ignored) {
            // Gracefully ignore corrupted/empty legacy workspace.json rather than blocking DSL editing
            return null;
        }
    }

    /**
     * Supplements Structurizr's built-in {@code copyLayoutInformationFrom} with a canonicalName-based match
     * and records which elements have persisted manual coordinates.
     */
    private static void applyCanonicalFallbackLayout(
        Workspace target,
        Workspace source,
        Map<String, Set<String>> manualElementIdsByView
    ) {
        Map<String, ModelView> sourceViews = new HashMap<>();
        for (ModelView sv : collectAllModelViews(source.getViews())) {
            sourceViews.put(sv.getKey(), sv);
        }

        for (ModelView tv : collectAllModelViews(target.getViews())) {
            ModelView sv = sourceViews.get(tv.getKey());
            if (sv == null) {
                continue;
            }
            boolean sourceWasManual = sv.getAutomaticLayout() == null;
            Map<String, ElementView> sourceByCanonical = new HashMap<>();
            Map<String, ElementView> sourceById = new HashMap<>();
            for (ElementView sev : sv.getElements()) {
                sourceById.put(sev.getId(), sev);
                if (sev.getElement() != null && sev.getElement().getCanonicalName() != null) {
                    sourceByCanonical.put(sev.getElement().getCanonicalName(), sev);
                }
            }

            Set<String> manualIds = manualElementIdsByView.computeIfAbsent(tv.getKey(), k -> new HashSet<>());
            for (ElementView tev : tv.getElements()) {
                ElementView matched = sourceById.get(tev.getId());
                if (matched == null && tev.getElement() != null && tev.getElement().getCanonicalName() != null) {
                    matched = sourceByCanonical.get(tev.getElement().getCanonicalName());
                }
                if (matched != null && (matched.getX() != 0 || matched.getY() != 0)) {
                    if (tev.getX() == 0 && tev.getY() == 0) {
                        tev.setX(matched.getX());
                        tev.setY(matched.getY());
                    }
                }
                boolean hasNonZero = tev.getX() != 0 || tev.getY() != 0;
                if (hasNonZero || (sourceWasManual && matched != null)) {
                    manualIds.add(tev.getId());
                }
            }

            Map<String, RelationshipView> sourceRelsById = new HashMap<>();
            for (RelationshipView srv : sv.getRelationships()) {
                sourceRelsById.put(srv.getId(), srv);
            }
            for (RelationshipView trv : tv.getRelationships()) {
                RelationshipView matchedRel = sourceRelsById.get(trv.getId());
                if (matchedRel != null
                    && (trv.getVertices() == null || trv.getVertices().isEmpty())
                    && matchedRel.getVertices() != null
                    && !matchedRel.getVertices().isEmpty()) {
                    trv.setVertices(new ArrayList<>(matchedRel.getVertices()));
                }
            }

            if (sourceWasManual && !manualIds.isEmpty()) {
                tv.disableAutomaticLayout();
            }
        }
    }

    private static List<Map<String, Object>> runInspections(Workspace workspace) {
        List<Map<String, Object>> list = new ArrayList<>();
        try {
            DefaultInspector inspector = new DefaultInspector(workspace);
            for (Violation v : inspector.getViolations()) {
                Map<String, Object> m = new LinkedHashMap<>();
                m.put("severity", v.getSeverity() != null ? v.getSeverity().name() : "INFO");
                m.put("type", nonNull(v.getType()));
                m.put("message", nonNull(v.getMessage()));
                list.add(m);
            }
        } catch (Exception ignored) {
            // Inspection errors should never block workspace rendering
        }
        return list;
    }

    private static Map<String, Object> buildSnapshotMap(
        Workspace workspace,
        Map<String, Set<String>> manualElementIdsByView,
        List<Map<String, Object>> violations
    ) {
        ViewSet viewSet = workspace.getViews();
        List<ModelView> allViews = collectAllModelViews(viewSet);

        // Index drilldown & parent view relationships
        String firstLandscapeKey = null;
        Map<String, String> systemContextBySysId = new HashMap<>();
        Map<String, String> containerViewBySysId = new HashMap<>();
        Map<String, String> componentViewByContainerId = new HashMap<>();

        for (ModelView mv : allViews) {
            if (mv instanceof SystemLandscapeView && firstLandscapeKey == null) {
                firstLandscapeKey = mv.getKey();
            } else if (mv instanceof SystemContextView scv && scv.getSoftwareSystemId() != null) {
                systemContextBySysId.putIfAbsent(scv.getSoftwareSystemId(), scv.getKey());
            } else if (mv instanceof ContainerView cv && cv.getSoftwareSystemId() != null) {
                containerViewBySysId.putIfAbsent(cv.getSoftwareSystemId(), cv.getKey());
            } else if (mv instanceof ComponentView compv && compv.getContainerId() != null) {
                componentViewByContainerId.putIfAbsent(compv.getContainerId(), compv.getKey());
            }
        }

        List<Map<String, Object>> serializedViews = new ArrayList<>();
        for (ModelView mv : allViews) {
            Set<String> manualIds = manualElementIdsByView.getOrDefault(mv.getKey(), Set.of());
            Map<String, Object> viewMap = new LinkedHashMap<>();
            viewMap.put("key", nonNull(mv.getKey()));
            viewMap.put("viewType", viewTypeName(mv));
            viewMap.put("title", resolveViewTitle(mv));
            viewMap.put("description", nonNull(mv.getDescription()));
            viewMap.put("scopeElementId", resolveScopeElementId(mv));
            viewMap.put("parentViewKey", resolveParentViewKey(
                mv, firstLandscapeKey, systemContextBySysId, containerViewBySysId
            ));
            viewMap.put("autoLayoutDirection", mv.getAutomaticLayout() != null
                && mv.getAutomaticLayout().getRankDirection() != null
                ? mv.getAutomaticLayout().getRankDirection().name()
                : null);

            Set<String> viewElementIds = new HashSet<>();
            for (ElementView ev : mv.getElements()) {
                viewElementIds.add(ev.getId());
            }

            Set<String> parentIdsWithChildren = new HashSet<>();
            for (ElementView ev : mv.getElements()) {
                Element el = ev.getElement();
                if (el != null && el.getParent() != null && viewElementIds.contains(el.getParent().getId())) {
                    parentIdsWithChildren.add(el.getParent().getId());
                }
            }

            List<ElementView> sortedElements = new ArrayList<>(mv.getElements());
            sortedElements.sort(Comparator.comparing(ElementView::getId));

            List<Map<String, Object>> nodes = new ArrayList<>();
            for (ElementView ev : sortedElements) {
                Element el = ev.getElement();
                if (el == null) {
                    continue;
                }
                Map<String, Object> node = new LinkedHashMap<>();
                node.put("id", nonNull(ev.getId()));
                node.put("canonicalName", nonNull(el.getCanonicalName()));
                node.put("modelElementId", resolveModelElementId(el));
                node.put("name", resolveElementName(el));
                node.put("kind", elementKind(el));
                node.put("description", resolveElementDescription(el));
                node.put("technology", resolveTechnology(el));
                node.put("tags", resolveElementTags(el));
                node.put("instances", el instanceof DeploymentNode dn ? nonNull(dn.getInstances()) : "");
                node.put("isGroup", parentIdsWithChildren.contains(ev.getId()));

                ElementStyle style = findStyleSafely(viewSet, el);
                node.put("iconUrl", style != null ? nonNull(style.getIcon()) : "");
                node.put("shape", style != null && style.getShape() != null ? style.getShape().name() : "");
                node.put("background", style != null ? nonNull(style.getBackground()) : "");
                node.put("color", style != null ? nonNull(style.getColor()) : "");
                node.put("stroke", style != null ? nonNull(style.getStroke()) : "");
                node.put("borderStyle", style != null && style.getBorder() != null ? style.getBorder().name() : "");

                String parentId = null;
                if (el.getParent() != null && viewElementIds.contains(el.getParent().getId())) {
                    parentId = el.getParent().getId();
                }
                node.put("parentId", parentId);

                String drilldown = resolveDrilldownViewKey(
                    mv, el, systemContextBySysId, containerViewBySysId, componentViewByContainerId
                );
                node.put("drilldownViewKey", drilldown);

                boolean hasManual = manualIds.contains(ev.getId()) || ev.getX() != 0 || ev.getY() != 0;
                node.put("hasManualPos", hasManual);
                node.put("x", (double) ev.getX());
                node.put("y", (double) ev.getY());
                nodes.add(node);
            }
            viewMap.put("nodes", nodes);

            List<RelationshipView> sortedRels = new ArrayList<>(mv.getRelationships());
            sortedRels.sort(Comparator.comparing(RelationshipView::getId));

            List<Map<String, Object>> edges = new ArrayList<>();
            for (RelationshipView rv : sortedRels) {
                Relationship rel = rv.getRelationship();
                if (rel == null) {
                    continue;
                }
                if (!viewElementIds.contains(rel.getSourceId()) || !viewElementIds.contains(rel.getDestinationId())) {
                    continue;
                }
                Map<String, Object> edge = new LinkedHashMap<>();
                edge.put("id", nonNull(rv.getId()));
                edge.put("sourceId", nonNull(rel.getSourceId()));
                edge.put("targetId", nonNull(rel.getDestinationId()));
                String desc = rv.getDescription() != null && !rv.getDescription().isBlank()
                    ? rv.getDescription()
                    : nonNull(rel.getDescription());
                edge.put("description", desc);
                edge.put("technology", nonNull(rel.getTechnology()));

                List<Map<String, Object>> verts = new ArrayList<>();
                Collection<Vertex> rawVerts = rv.getVertices();
                if (rawVerts != null) {
                    for (Vertex v : rawVerts) {
                        Map<String, Object> pt = new LinkedHashMap<>();
                        pt.put("x", (double) v.getX());
                        pt.put("y", (double) v.getY());
                        verts.add(pt);
                    }
                }
                edge.put("vertices", verts);
                edges.add(edge);
            }
            viewMap.put("edges", edges);
            serializedViews.add(viewMap);
        }

        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("workspaceName", nonNull(workspace.getName()));
        snapshot.put("workspaceDescription", nonNull(workspace.getDescription()));
        snapshot.put("views", serializedViews);
        snapshot.put("violations", violations);
        return snapshot;
    }

    private static List<ModelView> collectAllModelViews(ViewSet viewSet) {
        List<ModelView> views = new ArrayList<>();
        views.addAll(sortedByKey(viewSet.getSystemLandscapeViews()));
        views.addAll(sortedByKey(viewSet.getSystemContextViews()));
        views.addAll(sortedByKey(viewSet.getContainerViews()));
        views.addAll(sortedByKey(viewSet.getComponentViews()));
        views.addAll(sortedByKey(viewSet.getDeploymentViews()));
        views.addAll(sortedByKey(viewSet.getDynamicViews()));
        return views;
    }

    private static <T extends ModelView> List<T> sortedByKey(Collection<T> views) {
        List<T> list = new ArrayList<>(views);
        list.sort(Comparator.comparing(ModelView::getKey));
        return list;
    }

    private static ModelView findViewByKey(ViewSet viewSet, String key) {
        for (ModelView mv : collectAllModelViews(viewSet)) {
            if (key.equals(mv.getKey())) {
                return mv;
            }
        }
        return null;
    }

    private static String viewTypeName(ModelView mv) {
        if (mv instanceof SystemLandscapeView) return "SystemLandscape";
        if (mv instanceof SystemContextView) return "SystemContext";
        if (mv instanceof ContainerView) return "Container";
        if (mv instanceof ComponentView) return "Component";
        if (mv instanceof DeploymentView) return "Deployment";
        if (mv instanceof DynamicView) return "Dynamic";
        return "Custom";
    }

    private static String resolveViewTitle(ModelView mv) {
        if (mv.getTitle() != null && !mv.getTitle().isBlank()) {
            return mv.getTitle();
        }
        if (mv.getName() != null && !mv.getName().isBlank()) {
            return mv.getName();
        }
        return nonNull(mv.getKey());
    }

    private static String resolveScopeElementId(ModelView mv) {
        if (mv instanceof SystemContextView scv) return scv.getSoftwareSystemId();
        if (mv instanceof ContainerView cv) return cv.getSoftwareSystemId();
        if (mv instanceof ComponentView compv) return compv.getContainerId();
        if (mv instanceof DeploymentView dv) return dv.getSoftwareSystemId();
        if (mv instanceof DynamicView dynv) return dynv.getElementId();
        return null;
    }

    private static String resolveParentViewKey(
        ModelView mv,
        String firstLandscapeKey,
        Map<String, String> systemContextBySysId,
        Map<String, String> containerViewBySysId
    ) {
        if (mv instanceof SystemContextView) {
            return firstLandscapeKey;
        }
        if (mv instanceof ContainerView cv) {
            String sc = cv.getSoftwareSystemId() != null ? systemContextBySysId.get(cv.getSoftwareSystemId()) : null;
            return sc != null ? sc : firstLandscapeKey;
        }
        if (mv instanceof ComponentView compv && compv.getContainer() != null) {
            String sysId = compv.getContainer().getSoftwareSystem().getId();
            String cv = containerViewBySysId.get(sysId);
            if (cv != null) return cv;
            String sc = systemContextBySysId.get(sysId);
            return sc != null ? sc : firstLandscapeKey;
        }
        if (mv instanceof DeploymentView dv && dv.getSoftwareSystemId() != null) {
            String cv = containerViewBySysId.get(dv.getSoftwareSystemId());
            if (cv != null) return cv;
            return systemContextBySysId.get(dv.getSoftwareSystemId());
        }
        return null;
    }

    private static String resolveDrilldownViewKey(
        ModelView currentView,
        Element el,
        Map<String, String> systemContextBySysId,
        Map<String, String> containerViewBySysId,
        Map<String, String> componentViewByContainerId
    ) {
        if (el instanceof SoftwareSystem sys) {
            if (currentView instanceof SystemLandscapeView) {
                String sc = systemContextBySysId.get(sys.getId());
                if (sc != null && !sc.equals(currentView.getKey())) {
                    return sc;
                }
            }
            String cv = containerViewBySysId.get(sys.getId());
            if (cv != null && !cv.equals(currentView.getKey())) {
                return cv;
            }
        } else if (el instanceof Container c) {
            String compv = componentViewByContainerId.get(c.getId());
            if (compv != null && !compv.equals(currentView.getKey())) {
                return compv;
            }
        } else if (el instanceof ContainerInstance ci && ci.getContainer() != null) {
            String compv = componentViewByContainerId.get(ci.getContainer().getId());
            if (compv != null && !compv.equals(currentView.getKey())) {
                return compv;
            }
        }
        return null;
    }

    private static String elementKind(Element el) {
        if (el instanceof Person) return "Person";
        if (el instanceof SoftwareSystem) return "SoftwareSystem";
        if (el instanceof Container) return "Container";
        if (el instanceof Component) return "Component";
        if (el instanceof DeploymentNode) return "DeploymentNode";
        if (el instanceof InfrastructureNode) return "InfrastructureNode";
        if (el instanceof ContainerInstance) return "ContainerInstance";
        if (el instanceof SoftwareSystemInstance) return "SoftwareSystemInstance";
        return "Element";
    }

    private static String resolveElementName(Element el) {
        if (el instanceof ContainerInstance ci && ci.getContainer() != null) {
            return nonNull(ci.getContainer().getName());
        }
        if (el instanceof SoftwareSystemInstance si && si.getSoftwareSystem() != null) {
            return nonNull(si.getSoftwareSystem().getName());
        }
        return nonNull(el.getName());
    }

    private static String resolveTechnology(Element el) {
        if (el instanceof Container c) return nonNull(c.getTechnology());
        if (el instanceof Component c) return nonNull(c.getTechnology());
        if (el instanceof DeploymentNode d) return nonNull(d.getTechnology());
        if (el instanceof InfrastructureNode i) return nonNull(i.getTechnology());
        if (el instanceof ContainerInstance ci && ci.getContainer() != null) {
            return nonNull(ci.getContainer().getTechnology());
        }
        return "";
    }

    private static String resolveModelElementId(Element el) {
        if (el instanceof ContainerInstance ci) {
            return nonNull(ci.getContainerId());
        }
        if (el instanceof SoftwareSystemInstance si) {
            return nonNull(si.getSoftwareSystemId());
        }
        return nonNull(el.getId());
    }

    private static String resolveElementDescription(Element el) {
        if (el.getDescription() != null && !el.getDescription().isBlank()) {
            return el.getDescription();
        }
        if (el instanceof ContainerInstance ci && ci.getContainer() != null) {
            return nonNull(ci.getContainer().getDescription());
        }
        if (el instanceof SoftwareSystemInstance si && si.getSoftwareSystem() != null) {
            return nonNull(si.getSoftwareSystem().getDescription());
        }
        return "";
    }

    private static List<String> resolveElementTags(Element el) {
        List<String> tags = new ArrayList<>(parseTags(el.getTags()));
        if (el instanceof ContainerInstance ci && ci.getContainer() != null) {
            for (String t : parseTags(ci.getContainer().getTags())) {
                if (!tags.contains(t)) {
                    tags.add(t);
                }
            }
        } else if (el instanceof SoftwareSystemInstance si && si.getSoftwareSystem() != null) {
            for (String t : parseTags(si.getSoftwareSystem().getTags())) {
                if (!tags.contains(t)) {
                    tags.add(t);
                }
            }
        }
        return tags;
    }

    private static ElementStyle findStyleSafely(ViewSet viewSet, Element el) {
        try {
            ElementStyle style = viewSet.getConfiguration().getStyles().findElementStyle(el);
            if ((style == null || style.getIcon() == null || style.getIcon().isBlank())) {
                if (el instanceof ContainerInstance ci && ci.getContainer() != null) {
                    ElementStyle containerStyle = viewSet.getConfiguration().getStyles().findElementStyle(ci.getContainer());
                    if (containerStyle != null && containerStyle.getIcon() != null && !containerStyle.getIcon().isBlank()) {
                        return containerStyle;
                    }
                } else if (el instanceof SoftwareSystemInstance si && si.getSoftwareSystem() != null) {
                    ElementStyle sysStyle = viewSet.getConfiguration().getStyles().findElementStyle(si.getSoftwareSystem());
                    if (sysStyle != null && sysStyle.getIcon() != null && !sysStyle.getIcon().isBlank()) {
                        return sysStyle;
                    }
                }
            }
            return style;
        } catch (Exception ignored) {
            return null;
        }
    }

    private static List<String> parseTags(String tagsCsv) {
        if (tagsCsv == null || tagsCsv.isBlank()) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (String part : tagsCsv.split(",")) {
            String t = part.trim();
            if (!t.isEmpty()) {
                out.add(t);
            }
        }
        return out;
    }

    private static String nonNull(String s) {
        return s == null ? "" : s;
    }
}
