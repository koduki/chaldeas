import { useCallback, useEffect, useMemo, useRef, useState } from 'react';
import dagre from 'dagre';
import {
  Background,
  BackgroundVariant,
  Controls,
  MarkerType,
  MiniMap,
  ReactFlow,
  useEdgesState,
  useNodesState,
  type Edge,
  type NodeMouseHandler,
  type OnNodeDrag,
  type OnSelectionChangeFunc,
  type ReactFlowInstance
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import type { GraphNode, GraphView, Point, VisualMode } from '../types';
import { AlignmentGuides, type GuideLines } from './AlignmentGuides';
import { C4Node, type C4FlowNode } from './C4Node';
import { CloudResourceNode, type CloudFlowNode } from './CloudResourceNode';
import { DeploymentGroupNode, type DeploymentGroupFlowNode } from './DeploymentGroupNode';
import { EditableWaypointEdge, type WaypointEdge } from './EditableWaypointEdge';

export type StudioFlowNode = C4FlowNode | CloudFlowNode | DeploymentGroupFlowNode;

interface StudioCanvasProps {
  graph: GraphView | null;
  visualMode: VisualMode;
  readOnly?: boolean;
  compact?: boolean;
  adrPathsByElement?: Map<string, string[]>;
  onZoomIn: (viewKey: string) => void;
  onOpenAdrs?: (paths: string[]) => void;
  onSelectionChange?: (selection: { nodeIds: string[]; edgeIds: string[] }) => void;
  onPersistLayout?: (
    viewKey: string,
    nodes: Array<{ id: string; x: number; y: number }>,
    edges: Array<{ id: string; vertices: Point[] }>
  ) => void;
  onResetLayout?: (viewKey: string) => void;
}

const nodeTypes = {
  c4Node: C4Node,
  cloudNode: CloudResourceNode,
  deploymentGroupNode: DeploymentGroupNode
};

const edgeTypes = {
  waypointEdge: EditableWaypointEdge
};

const SNAP_THRESHOLD = 6;

function sortParentsBeforeChildren(nodes: GraphNode[]): GraphNode[] {
  const byId = new Map<string, GraphNode>(nodes.map((n) => [n.id, n]));
  const depthCache = new Map<string, number>();

  const getDepth = (id: string, stack = new Set<string>()): number => {
    const cached = depthCache.get(id);
    if (cached !== undefined) return cached;
    const node = byId.get(id);
    if (!node || !node.parentId || !byId.has(node.parentId) || stack.has(id)) {
      depthCache.set(id, 0);
      return 0;
    }
    stack.add(id);
    const depth = getDepth(node.parentId, stack) + 1;
    stack.delete(id);
    depthCache.set(id, depth);
    return depth;
  };

  return [...nodes].sort((a, b) => getDepth(a.id) - getDepth(b.id));
}

function lookupAdrs(node: GraphNode, adrMap?: Map<string, string[]>): string[] | undefined {
  if (!adrMap || adrMap.size === 0) return undefined;
  const candidates = [node.id, node.modelElementId, node.canonicalName, node.name]
    .filter((v): v is string => Boolean(v && v.trim().length > 0));
  const collected = new Set<string>();
  for (const key of candidates) {
    for (const p of adrMap.get(key) ?? []) {
      collected.add(p);
    }
    for (const p of adrMap.get(key.toLowerCase()) ?? []) {
      collected.add(p);
    }
  }
  return collected.size > 0 ? [...collected] : undefined;
}

function getNodeSize(node: StudioFlowNode): { width: number; height: number } {
  const gn = node.data.graphNode;
  const styleWidth = typeof node.style?.width === 'number' ? node.style.width : undefined;
  const styleHeight = typeof node.style?.height === 'number' ? node.style.height : undefined;
  const width = node.measured?.width ?? styleWidth ?? (gn.width > 0 ? gn.width : gn.isGroup ? 360 : 240);
  const height = node.measured?.height ?? styleHeight ?? (gn.height > 0 ? gn.height : gn.isGroup ? 200 : 124);
  return { width, height };
}

function getAbsolutePosition(
  node: StudioFlowNode,
  nodeMap: Map<string, StudioFlowNode>,
  seen = new Set<string>()
): Point {
  if (!node.parentId || seen.has(node.id)) {
    return { x: node.position.x, y: node.position.y };
  }
  const parent = nodeMap.get(node.parentId);
  if (!parent) {
    return { x: node.position.x, y: node.position.y };
  }
  seen.add(node.id);
  const pPos = getAbsolutePosition(parent, nodeMap, seen);
  return {
    x: pPos.x + node.position.x,
    y: pPos.y + node.position.y
  };
}

function toAbsolutePositions(flowNodes: StudioFlowNode[]): Array<{ id: string; x: number; y: number }> {
  const nodeMap = new Map<string, StudioFlowNode>(flowNodes.map((n) => [n.id, n]));
  return flowNodes.map((n) => {
    const abs = getAbsolutePosition(n, nodeMap);
    return {
      id: n.id,
      x: Math.round(abs.x),
      y: Math.round(abs.y)
    };
  });
}

export function StudioCanvas({
  graph,
  visualMode,
  readOnly = false,
  compact = false,
  adrPathsByElement,
  onZoomIn,
  onOpenAdrs,
  onSelectionChange,
  onPersistLayout,
  onResetLayout
}: StudioCanvasProps) {
  const [nodes, setNodes, onNodesChange] = useNodesState<StudioFlowNode>([]);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>([]);
  const [guides, setGuides] = useState<GuideLines>({ vertical: [], horizontal: [] });
  const flowInstanceRef = useRef<ReactFlowInstance<StudioFlowNode, Edge> | null>(null);
  const lastViewKeyRef = useRef<string>('');
  const lastSelectionKeyRef = useRef<string>('|');
  const snapDeltaRef = useRef<{ nodeId: string; dx: number; dy: number } | null>(null);

  const serializeEdgesPayload = useCallback((edgeList: Edge[]): Array<{ id: string; vertices: Point[] }> => {
    return edgeList.map((e) => {
      const wp = e as WaypointEdge;
      return {
        id: e.id,
        vertices: wp.data?.vertices ?? []
      };
    });
  }, []);

  const handleUpdateEdgeVertices = useCallback(
    (edgeId: string, nextVertices: Point[]) => {
      if (readOnly || !graph) return;
      const currentEdges = flowInstanceRef.current?.getEdges() ?? edges;
      const updatedEdges = currentEdges.map((e) =>
        e.id === edgeId
          ? {
              ...e,
              data: {
                ...(e.data ?? {}),
                vertices: nextVertices
              }
            }
          : e
      );
      setEdges(updatedEdges);

      const currentNodes = flowInstanceRef.current?.getNodes() ?? nodes;
      onPersistLayout?.(graph.key, toAbsolutePositions(currentNodes), serializeEdgesPayload(updatedEdges));
    },
    [edges, graph, nodes, onPersistLayout, readOnly, serializeEdgesPayload, setEdges]
  );

  const mappedNodes: StudioFlowNode[] = useMemo(() => {
    if (!graph) return [];
    const ordered = sortParentsBeforeChildren(graph.nodes);
    const idSet = new Set(ordered.map((n) => n.id));

    return ordered.map((n) => {
      const adrPaths = lookupAdrs(n, adrPathsByElement);
      const validParentId = n.parentId && idSet.has(n.parentId) ? n.parentId : undefined;

      if (n.isGroup) {
        return {
          id: n.id,
          type: 'deploymentGroupNode',
          parentId: validParentId,
          position: { x: n.x, y: n.y },
          style: {
            width: Math.max(260, n.width || 360),
            height: Math.max(160, n.height || 200)
          },
          zIndex: 0,
          data: {
            graphNode: n,
            visualMode,
            onZoomIn,
            adrPaths,
            onSelectAdrs: onOpenAdrs
          }
        } satisfies DeploymentGroupFlowNode;
      }

      if (visualMode === 'cloud') {
        return {
          id: n.id,
          type: 'cloudNode',
          parentId: validParentId,
          position: { x: n.x, y: n.y },
          zIndex: 10,
          data: {
            graphNode: n,
            onZoomIn,
            adrPaths,
            onSelectAdrs: onOpenAdrs
          }
        } satisfies CloudFlowNode;
      }

      return {
        id: n.id,
        type: 'c4Node',
        parentId: validParentId,
        position: { x: n.x, y: n.y },
        zIndex: 10,
        data: {
          graphNode: n,
          onZoomIn,
          adrPaths,
          onSelectAdrs: onOpenAdrs
        }
      } satisfies C4FlowNode;
    });
  }, [adrPathsByElement, graph, onOpenAdrs, onZoomIn, visualMode]);

  const mappedEdges: WaypointEdge[] = useMemo(() => {
    if (!graph) return [];
    return graph.edges.map((e) => {
      const labelText = e.technology ? `${e.label} [${e.technology}]` : e.label;
      return {
        id: e.id,
        source: e.source,
        target: e.target,
        type: 'waypointEdge',
        animated: graph.viewType === 'Dynamic',
        style: { stroke: '#64748b', strokeWidth: 1.75 },
        markerEnd: {
          type: MarkerType.ArrowClosed,
          color: '#64748b',
          width: 18,
          height: 18
        },
        data: {
          vertices: e.vertices ?? [],
          labelText,
          readOnly,
          onUpdateVertices: handleUpdateEdgeVertices
        }
      };
    });
  }, [graph, handleUpdateEdgeVertices, readOnly]);

  useEffect(() => {
    setNodes(mappedNodes);
    setEdges(mappedEdges);

    if (graph && graph.key !== lastViewKeyRef.current) {
      lastViewKeyRef.current = graph.key;
      lastSelectionKeyRef.current = '|';
      window.requestAnimationFrame(() => {
        flowInstanceRef.current?.fitView({ padding: compact ? 0.14 : 0.2, duration: 200 });
      });
    }
  }, [compact, graph, mappedEdges, mappedNodes, setEdges, setNodes]);

  const handleSelectionChange: OnSelectionChangeFunc<StudioFlowNode, Edge> = useCallback(
    ({ nodes: selectedNodes, edges: selectedEdges }) => {
      if (!onSelectionChange) return;
      const nodeIds = Array.from(new Set(selectedNodes.map((n) => n.id))).sort();
      const edgeIds = Array.from(new Set(selectedEdges.map((e) => e.id))).sort();
      const selectionKey = `${nodeIds.join(',')}|${edgeIds.join(',')}`;
      if (selectionKey === lastSelectionKeyRef.current) {
        return;
      }
      lastSelectionKeyRef.current = selectionKey;
      onSelectionChange({ nodeIds, edgeIds });
    },
    [onSelectionChange]
  );

  const handleNodeDoubleClick: NodeMouseHandler<StudioFlowNode> = useCallback(
    (_event, node) => {
      const targetKey = node.data.graphNode.drilldownViewKey;
      if (targetKey) {
        onZoomIn(targetKey);
      }
    },
    [onZoomIn]
  );

  const handleNodeDrag: OnNodeDrag<StudioFlowNode> = useCallback(
    (_event, draggedNode) => {
      if (readOnly) return;
      const currentNodes = flowInstanceRef.current?.getNodes() ?? nodes;
      const nodeMap = new Map<string, StudioFlowNode>(currentNodes.map((n) => [n.id, n]));
      const dragAbs = getAbsolutePosition(draggedNode, nodeMap);
      const dragSize = getNodeSize(draggedNode);

      const dragXs = [dragAbs.x, dragAbs.x + dragSize.width / 2, dragAbs.x + dragSize.width];
      const dragYs = [dragAbs.y, dragAbs.y + dragSize.height / 2, dragAbs.y + dragSize.height];

      let bestDx = 0;
      let minAbsDx = SNAP_THRESHOLD + 1;
      let guideX: number | null = null;

      let bestDy = 0;
      let minAbsDy = SNAP_THRESHOLD + 1;
      let guideY: number | null = null;

      for (const peer of currentNodes) {
        if (peer.id === draggedNode.id || peer.selected || peer.data.graphNode.isGroup) {
          continue;
        }
        const peerAbs = getAbsolutePosition(peer, nodeMap);
        const peerSize = getNodeSize(peer);
        const peerXs = [peerAbs.x, peerAbs.x + peerSize.width / 2, peerAbs.x + peerSize.width];
        const peerYs = [peerAbs.y, peerAbs.y + peerSize.height / 2, peerAbs.y + peerSize.height];

        for (const px of peerXs) {
          for (const dxAnchor of dragXs) {
            const diff = px - dxAnchor;
            if (Math.abs(diff) <= SNAP_THRESHOLD && Math.abs(diff) < minAbsDx) {
              minAbsDx = Math.abs(diff);
              bestDx = diff;
              guideX = px;
            }
          }
        }

        for (const py of peerYs) {
          for (const dyAnchor of dragYs) {
            const diff = py - dyAnchor;
            if (Math.abs(diff) <= SNAP_THRESHOLD && Math.abs(diff) < minAbsDy) {
              minAbsDy = Math.abs(diff);
              bestDy = diff;
              guideY = py;
            }
          }
        }
      }

      if (guideX !== null || guideY !== null) {
        snapDeltaRef.current = { nodeId: draggedNode.id, dx: bestDx, dy: bestDy };
        setGuides({
          vertical: guideX !== null ? [guideX] : [],
          horizontal: guideY !== null ? [guideY] : []
        });
      } else {
        snapDeltaRef.current = null;
        setGuides({ vertical: [], horizontal: [] });
      }
    },
    [nodes, readOnly]
  );

  const handleNodeDragStop: OnNodeDrag<StudioFlowNode> = useCallback(
    (_event, draggedNode) => {
      setGuides({ vertical: [], horizontal: [] });
      if (readOnly || !graph) {
        snapDeltaRef.current = null;
        return;
      }

      const snap = snapDeltaRef.current;
      snapDeltaRef.current = null;

      const currentNodes = flowInstanceRef.current?.getNodes() ?? nodes;
      const adjustedNodes =
        snap && snap.nodeId === draggedNode.id && (snap.dx !== 0 || snap.dy !== 0)
          ? currentNodes.map((n) => {
              if (n.id === draggedNode.id || (draggedNode.selected && n.selected)) {
                return {
                  ...n,
                  position: {
                    x: Math.round(n.position.x + snap.dx),
                    y: Math.round(n.position.y + snap.dy)
                  }
                };
              }
              return n;
            })
          : currentNodes;

      if (adjustedNodes !== currentNodes) {
        setNodes(adjustedNodes);
      }

      const currentEdges = flowInstanceRef.current?.getEdges() ?? edges;
      onPersistLayout?.(
        graph.key,
        toAbsolutePositions(adjustedNodes),
        serializeEdgesPayload(currentEdges)
      );
    },
    [edges, graph, nodes, onPersistLayout, readOnly, serializeEdgesPayload, setNodes]
  );

  const handleAutoTidy = useCallback(() => {
    if (readOnly || !graph || graph.nodes.length === 0) return;

    const currentNodes = flowInstanceRef.current?.getNodes() ?? nodes;
    const nodeMap = new Map<string, StudioFlowNode>(currentNodes.map((n) => [n.id, n]));
    const g = new dagre.graphlib.Graph({ compound: true });
    g.setGraph({
      rankdir: 'TB',
      nodesep: 52,
      ranksep: 72,
      edgesep: 28,
      marginx: 40,
      marginy: 40
    });
    g.setDefaultEdgeLabel(() => ({}));

    const sizeMap = new Map<string, { width: number; height: number }>();
    for (const n of currentNodes) {
      const sz = getNodeSize(n);
      sizeMap.set(n.id, sz);
      if (n.data.graphNode.isGroup) {
        g.setNode(n.id, { label: n.data.graphNode.name });
      } else {
        g.setNode(n.id, { width: sz.width, height: sz.height });
      }
    }

    for (const n of currentNodes) {
      if (n.parentId && nodeMap.has(n.parentId)) {
        g.setParent(n.id, n.parentId);
      }
    }

    for (const e of graph.edges) {
      const src = nodeMap.get(e.source);
      const tgt = nodeMap.get(e.target);
      if (!src || !tgt || src.id === tgt.id) continue;
      if (src.data.graphNode.isGroup || tgt.data.graphNode.isGroup) continue;
      g.setEdge(e.source, e.target);
    }

    try {
      dagre.layout(g);
    } catch {
      return;
    }

    // Extract absolute boxes for leaf nodes and compute enclosing bounds for groups bottom-up
    const absBoxes = new Map<string, { x: number; y: number; width: number; height: number }>();
    for (const n of currentNodes) {
      if (n.data.graphNode.isGroup) continue;
      const layoutNode = g.node(n.id);
      const sz = sizeMap.get(n.id) ?? { width: 240, height: 124 };
      if (layoutNode && Number.isFinite(layoutNode.x) && Number.isFinite(layoutNode.y)) {
        absBoxes.set(n.id, {
          x: Math.round(layoutNode.x - sz.width / 2),
          y: Math.round(layoutNode.y - sz.height / 2),
          width: sz.width,
          height: sz.height
        });
      } else {
        const curAbs = getAbsolutePosition(n, nodeMap);
        absBoxes.set(n.id, { x: curAbs.x, y: curAbs.y, width: sz.width, height: sz.height });
      }
    }

    const childrenByParent = new Map<string, StudioFlowNode[]>();
    for (const n of currentNodes) {
      if (!n.parentId) continue;
      const list = childrenByParent.get(n.parentId) ?? [];
      list.push(n);
      childrenByParent.set(n.parentId, list);
    }

    const orderedDesc = sortParentsBeforeChildren(graph.nodes).reverse();
    for (const rawNode of orderedDesc) {
      if (!rawNode.isGroup) continue;
      const children = childrenByParent.get(rawNode.id) ?? [];
      const childBoxes = children
        .map((c) => absBoxes.get(c.id))
        .filter((b): b is { x: number; y: number; width: number; height: number } => Boolean(b));

      if (childBoxes.length === 0) {
        const layoutNode = g.node(rawNode.id);
        const sz = sizeMap.get(rawNode.id) ?? { width: 320, height: 180 };
        const x = layoutNode && Number.isFinite(layoutNode.x) ? Math.round(layoutNode.x - sz.width / 2) : rawNode.x;
        const y = layoutNode && Number.isFinite(layoutNode.y) ? Math.round(layoutNode.y - sz.height / 2) : rawNode.y;
        absBoxes.set(rawNode.id, { x, y, width: sz.width, height: sz.height });
      } else {
        const padX = 28;
        const padTop = 56;
        const padBottom = 26;
        const minX = Math.min(...childBoxes.map((b) => b.x)) - padX;
        const minY = Math.min(...childBoxes.map((b) => b.y)) - padTop;
        const maxX = Math.max(...childBoxes.map((b) => b.x + b.width)) + padX;
        const maxY = Math.max(...childBoxes.map((b) => b.y + b.height)) + padBottom;
        absBoxes.set(rawNode.id, {
          x: Math.round(minX),
          y: Math.round(minY),
          width: Math.round(maxX - minX),
          height: Math.round(maxY - minY)
        });
      }
    }

    const tidiedNodes: StudioFlowNode[] = currentNodes.map((n) => {
      const box = absBoxes.get(n.id);
      if (!box) return n;
      const parentBox = n.parentId ? absBoxes.get(n.parentId) : undefined;
      const relPos = parentBox
        ? { x: box.x - parentBox.x, y: box.y - parentBox.y }
        : { x: box.x, y: box.y };

      if (n.type === 'deploymentGroupNode') {
        return {
          ...n,
          position: relPos,
          style: { ...n.style, width: box.width, height: box.height },
          data: {
            ...n.data,
            graphNode: { ...n.data.graphNode, x: relPos.x, y: relPos.y, width: box.width, height: box.height }
          }
        };
      }
      return {
        ...n,
        position: relPos
      };
    });

    const clearedEdges = (flowInstanceRef.current?.getEdges() ?? edges).map((e) => ({
      ...e,
      data: { ...(e.data ?? {}), vertices: [] }
    }));

    setNodes(tidiedNodes);
    setEdges(clearedEdges);
    window.requestAnimationFrame(() => {
      flowInstanceRef.current?.fitView({ padding: 0.2, duration: 200 });
    });

    const absPayload = currentNodes.map((n) => {
      const box = absBoxes.get(n.id);
      return {
        id: n.id,
        x: Math.round(box?.x ?? n.position.x),
        y: Math.round(box?.y ?? n.position.y)
      };
    });
    onPersistLayout?.(graph.key, absPayload, []);
  }, [edges, graph, nodes, onPersistLayout, readOnly, setEdges, setNodes]);

  return (
    <div className={`canvas-wrapper ${compact ? 'is-compact' : ''}`}>
      {!readOnly && graph && (
        <div className="canvas-floating-tools">
          <button
            type="button"
            className="canvas-tool-btn"
            onClick={handleAutoTidy}
            title="Auto-arrange nodes with Dagre and save to workspace.json"
          >
            Auto Tidy
          </button>
          {onResetLayout && (
            <button
              type="button"
              className="canvas-tool-btn"
              onClick={() => onResetLayout(graph.key)}
              title="Reset manual coordinates in workspace.json"
            >
              Reset Layout
            </button>
          )}
        </div>
      )}

      <ReactFlow<StudioFlowNode, Edge>
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        edgeTypes={edgeTypes}
        onNodesChange={onNodesChange}
        onEdgesChange={onEdgesChange}
        onSelectionChange={handleSelectionChange}
        onNodeDoubleClick={handleNodeDoubleClick}
        onNodeDrag={handleNodeDrag}
        onNodeDragStop={handleNodeDragStop}
        nodesDraggable={!readOnly}
        nodesConnectable={false}
        elementsSelectable
        multiSelectionKeyCode="Shift"
        selectionKeyCode="Shift"
        onInit={(instance) => {
          flowInstanceRef.current = instance;
          window.requestAnimationFrame(() =>
            instance.fitView({ padding: compact ? 0.14 : 0.2 })
          );
        }}
        snapToGrid={!readOnly}
        snapGrid={[8, 8]}
        fitView
        fitViewOptions={{ padding: compact ? 0.14 : 0.2 }}
        proOptions={{ hideAttribution: true }}
      >
        <AlignmentGuides guides={guides} />
        <Background variant={BackgroundVariant.Dots} gap={20} size={1.2} color="#d6d3c8" />
        <Controls position="bottom-right" showInteractive={!readOnly} />
        {!compact && (
          <MiniMap<StudioFlowNode>
            position="top-right"
            pannable
            zoomable
            nodeColor={(n) => {
              if (n.data.graphNode.isGroup) return 'rgba(148, 163, 184, 0.35)';
              const kind = n.data.graphNode.kind.toLowerCase();
              if (kind === 'person') return '#0f766e';
              if (kind === 'softwaresystem') return '#1d4ed8';
              if (kind === 'container') return '#0369a1';
              if (kind === 'component') return '#0e7490';
              if (kind === 'deploymentnode' || kind === 'containerinstance') return '#0284c7';
              return '#64748b';
            }}
            maskColor="rgba(245, 244, 239, 0.72)"
          />
        )}
      </ReactFlow>

      <div className="canvas-footer-hint">
        {readOnly
          ? 'Interactive diagram · Double-click highlighted elements or click Zoom ↗ to drill down'
          : 'Drag nodes (Shift+Drag multi-select) · Select edges to edit waypoints · Layout saved to workspace.json'}
      </div>
    </div>
  );
}
