package chaldeas.adapters;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.modelcontextprotocol.json.jackson2.JacksonMcpJsonMapper;
import io.modelcontextprotocol.json.schema.jackson2.DefaultJsonSchemaValidator;
import io.modelcontextprotocol.server.McpServer;
import io.modelcontextprotocol.server.McpServerFeatures;
import io.modelcontextprotocol.server.McpSyncServer;
import io.modelcontextprotocol.server.transport.StdioServerTransportProvider;
import io.modelcontextprotocol.spec.McpSchema;

import java.io.InputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Supplier;

/**
 * Official MCP Java SDK 2.1.0 STDIO server adapter exposing Chaldeas architecture tools.
 * Explicitly wires Jackson 2.x mapper and JSON Schema validator to avoid ServiceLoader fragility in fatJars.
 */
public final class McpServerAdapter implements AutoCloseable {

    private static final String SERVER_NAME = "chaldeas";
    private static final String SERVER_VERSION = "0.1.0";
    private static final ObjectMapper MAPPER = new ObjectMapper();
    private static final TypeReference<Map<String, Object>> MAP_TYPE = new TypeReference<>() {};

    private final McpSyncServer server;
    private final AtomicBoolean closed = new AtomicBoolean(false);

    private McpServerAdapter(McpSyncServer server) {
        this.server = server;
    }

    /**
     * Starts an MCP STDIO server bound to the provided streams.
     */
    public static McpServerAdapter startStdio(McpToolExecutor executor, InputStream in, OutputStream out) {
        Objects.requireNonNull(executor, "executor must not be null");
        Objects.requireNonNull(in, "in must not be null");
        Objects.requireNonNull(out, "out must not be null");

        JacksonMcpJsonMapper jsonMapper = new JacksonMcpJsonMapper(MAPPER);
        DefaultJsonSchemaValidator schemaValidator = new DefaultJsonSchemaValidator(MAPPER);
        StdioServerTransportProvider transportProvider = new StdioServerTransportProvider(jsonMapper, in, out);

        McpSyncServer syncServer = McpServer.sync(transportProvider)
            .jsonMapper(jsonMapper)
            .jsonSchemaValidator(schemaValidator)
            .serverInfo(McpSchema.Implementation.builder(SERVER_NAME, SERVER_VERSION).build())
            .capabilities(McpSchema.ServerCapabilities.builder().tools(false).build())
            .tools(buildTools(executor))
            .build();

        return new McpServerAdapter(syncServer);
    }

    /**
     * Starts an MCP STDIO server bound to standard input and output streams.
     */
    public static McpServerAdapter startStdio(McpToolExecutor executor) {
        return startStdio(executor, System.in, System.out);
    }

    @Override
    public void close() {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        try {
            server.closeGracefully();
        } catch (RuntimeException ignored) {
            server.close();
        }
    }

    private static List<McpServerFeatures.SyncToolSpecification> buildTools(McpToolExecutor executor) {
        List<McpServerFeatures.SyncToolSpecification> tools = new ArrayList<>(8);

        // 1. validate_dsl
        tools.add(toolSpec(
            "validate_dsl",
            "Validate candidate Structurizr DSL in-memory without writing to disk.",
            objectSchema(
                Map.of("dsl", stringProp("Candidate Structurizr DSL text to validate")),
                List.of("dsl")
            ),
            args -> executor.validateDsl(requiredStringArg(args, "dsl"))
        ));

        // 2. inspect_workspace
        tools.add(toolSpec(
            "inspect_workspace",
            "Run Structurizr workspace inspection on repository workspace.dsl or optional candidate DSL without writing to disk.",
            objectSchema(
                Map.of("dsl", stringProp("Optional candidate Structurizr DSL text to inspect")),
                List.of()
            ),
            args -> executor.inspectWorkspace(optionalStringArg(args, "dsl"))
        ));

        // 3. get_workspace_summary
        tools.add(toolSpec(
            "get_workspace_summary",
            "Return workspace metadata, view summaries, bidirectional doc/ADR links, and inspection violation counts.",
            objectSchema(Map.of(), List.of()),
            args -> executor.getWorkspaceSummary()
        ));

        // 4. get_selection_context
        Map<String, Object> selectionProps = new LinkedHashMap<>();
        selectionProps.put("viewKey", stringProp("Structurizr view key"));
        selectionProps.put("nodeIds", stringArrayProp("Optional selected node IDs"));
        selectionProps.put("edgeIds", stringArrayProp("Optional selected edge IDs"));
        selectionProps.put("includeAdrContent", booleanProp("Whether to include linked ADR and spec Markdown content"));
        tools.add(toolSpec(
            "get_selection_context",
            "Build structured architecture context for selected view elements and relationships.",
            objectSchema(selectionProps, List.of("viewKey")),
            args -> executor.getSelectionContext(
                requiredStringArg(args, "viewKey"),
                optionalStringListArg(args, "nodeIds"),
                optionalStringListArg(args, "edgeIds"),
                optionalBooleanArg(args, "includeAdrContent", false)
            )
        ));

        // 5. list_docs
        tools.add(toolSpec(
            "list_docs",
            "List Markdown documentation files under docs/.",
            objectSchema(Map.of(), List.of()),
            args -> executor.listDocs()
        ));

        // 6. read_doc
        tools.add(toolSpec(
            "read_doc",
            "Read a repository-confined Markdown document under docs/**/*.md.",
            objectSchema(
                Map.of("path", stringProp("Repository-relative Markdown path under docs/")),
                List.of("path")
            ),
            args -> executor.readDoc(requiredStringArg(args, "path"))
        ));

        // 7. save_dsl
        Map<String, Object> saveDslProps = new LinkedHashMap<>();
        saveDslProps.put("dsl", stringProp("Validated Structurizr DSL content to persist to workspace.dsl"));
        saveDslProps.put("viewKey", stringProp("Optional view key to select in response"));
        tools.add(toolSpec(
            "save_dsl",
            "Validate and persist Structurizr DSL to docs/architecture/workspace.dsl without modifying workspace.json.",
            objectSchema(saveDslProps, List.of("dsl")),
            args -> executor.saveDsl(
                requiredStringArg(args, "dsl"),
                optionalStringArg(args, "viewKey")
            )
        ));

        // 8. save_doc
        Map<String, Object> saveDocProps = new LinkedHashMap<>();
        saveDocProps.put("path", stringProp("Repository-relative Markdown path under docs/**/*.md"));
        saveDocProps.put("content", stringProp("Non-blank Markdown content to save"));
        tools.add(toolSpec(
            "save_doc",
            "Validate and save a repository-confined Markdown document under docs/**/*.md.",
            objectSchema(saveDocProps, List.of("path", "content")),
            args -> executor.saveDoc(
                requiredStringArg(args, "path"),
                requiredStringArg(args, "content")
            )
        ));

        return Collections.unmodifiableList(tools);
    }

    @FunctionalInterface
    private interface ToolHandler {
        McpToolExecutor.ToolCallOutcome handle(Map<String, Object> arguments);
    }

    private static McpServerFeatures.SyncToolSpecification toolSpec(
        String name,
        String description,
        Map<String, Object> inputSchema,
        ToolHandler handler
    ) {
        McpSchema.Tool tool = McpSchema.Tool.builder(name, inputSchema)
            .description(description)
            .build();

        return McpServerFeatures.SyncToolSpecification.builder()
            .tool(tool)
            .callHandler((exchange, request) -> executeSafely(() -> {
                Map<String, Object> args = request != null && request.arguments() != null
                    ? request.arguments()
                    : Map.of();
                return handler.handle(args);
            }))
            .build();
    }

    private static McpSchema.CallToolResult executeSafely(Supplier<McpToolExecutor.ToolCallOutcome> action) {
        try {
            McpToolExecutor.ToolCallOutcome outcome = action.get();
            if (outcome == null) {
                return errorResult("Tool returned null outcome");
            }
            if (!outcome.ok()) {
                String message = outcome.payloadOrError() != null && !outcome.payloadOrError().isBlank()
                    ? outcome.payloadOrError()
                    : "Tool execution failed";
                return errorResult(message);
            }
            String payload = outcome.payloadOrError() != null ? outcome.payloadOrError() : "{}";
            McpSchema.CallToolResult.Builder resultBuilder = McpSchema.CallToolResult.builder()
                .addTextContent(payload)
                .isError(false);

            try {
                JsonNode node = MAPPER.readTree(payload);
                if (node != null && node.isObject()) {
                    Map<String, Object> structured = MAPPER.convertValue(node, MAP_TYPE);
                    resultBuilder.structuredContent(structured);
                }
            } catch (JsonProcessingException | IllegalArgumentException ignored) {
                // Keep text payload without structuredContent when payload is not a JSON object.
            }

            return resultBuilder.build();
        } catch (Exception e) {
            String message = e.getMessage() != null && !e.getMessage().isBlank()
                ? e.getMessage()
                : e.getClass().getSimpleName();
            return errorResult(message);
        }
    }

    private static McpSchema.CallToolResult errorResult(String message) {
        String safeMessage = message != null && !message.isBlank() ? message : "Tool execution failed";
        String json;
        try {
            json = MAPPER.writeValueAsString(Map.of("error", safeMessage));
        } catch (JsonProcessingException e) {
            json = "{\"error\":\"Tool execution failed\"}";
        }
        return McpSchema.CallToolResult.builder()
            .addTextContent(json)
            .isError(true)
            .build();
    }

    private static Map<String, Object> objectSchema(Map<String, Object> properties, List<String> required) {
        Map<String, Object> schema = new LinkedHashMap<>();
        schema.put("type", "object");
        schema.put("properties", new LinkedHashMap<>(properties));
        schema.put("required", List.copyOf(required));
        schema.put("additionalProperties", false);
        return Collections.unmodifiableMap(schema);
    }

    private static Map<String, Object> stringProp(String description) {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "string");
        prop.put("description", description);
        return prop;
    }

    private static Map<String, Object> booleanProp(String description) {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "boolean");
        prop.put("description", description);
        return prop;
    }

    private static Map<String, Object> stringArrayProp(String description) {
        Map<String, Object> prop = new LinkedHashMap<>();
        prop.put("type", "array");
        prop.put("items", Map.of("type", "string"));
        prop.put("description", description);
        return prop;
    }

    private static String requiredStringArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null) {
            throw new IllegalArgumentException("Missing required argument: " + key);
        }
        if (!(value instanceof String str)) {
            throw new IllegalArgumentException("Argument '" + key + "' must be a string");
        }
        return str;
    }

    private static Optional<String> optionalStringArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null) {
            return Optional.empty();
        }
        if (!(value instanceof String str)) {
            throw new IllegalArgumentException("Argument '" + key + "' must be a string");
        }
        return Optional.of(str);
    }

    private static List<String> optionalStringListArg(Map<String, Object> args, String key) {
        Object value = args.get(key);
        if (value == null) {
            return List.of();
        }
        if (!(value instanceof List<?> rawList)) {
            throw new IllegalArgumentException("Argument '" + key + "' must be an array of strings");
        }
        List<String> result = new ArrayList<>(rawList.size());
        for (Object item : rawList) {
            if (!(item instanceof String str)) {
                throw new IllegalArgumentException("Argument '" + key + "' must contain only strings");
            }
            result.add(str);
        }
        return List.copyOf(result);
    }

    private static boolean optionalBooleanArg(Map<String, Object> args, String key, boolean defaultValue) {
        Object value = args.get(key);
        if (value == null) {
            return defaultValue;
        }
        if (!(value instanceof Boolean bool)) {
            throw new IllegalArgumentException("Argument '" + key + "' must be a boolean");
        }
        return bool;
    }
}
