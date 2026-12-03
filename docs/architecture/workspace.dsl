workspace "Chaldeas" "Human + AI Agent Git-Local-First Living Documentation Platform" {

    !identifiers hierarchical

    model {
        developer = person "Software Architect / Developer" "Edits Structurizr DSL, drags layouts visually, reviews diffs and ADRs."
        aiAgent = person "AI Coding Agent" "Antigravity CLI, Claude Code, or Gemini CLI collaborating via MCP / ACP."

        gitRepo = softwareSystem "Local Git Repository" "Stores workspace.dsl, workspace.json, Markdown specs, ADRs, and source code." {
            tags "External"
        }

        chaldeas = softwareSystem "Chaldeas Platform" "Docs-as-Code Studio and Portal combining C4 diagrams, Markdown specs, ADRs, and AI agents." {
            webStudio = container "Web Studio & Portal" "2-pane / 3-pane interactive editor with React Flow canvas and Monaco DSL editor." "React 19, TypeScript, Vite, React Flow, Monaco" {
                tags "WebBrowser"
            }

            localServer = container "Local JVM Server (:server)" "Serves SPA assets, HTTP/WebSocket JSON-RPC 2.0 API, file watcher, and localhost security guard." "Java 25, Javalin"

            ngjCore = container "NGJ Domain Core (:core)" "Pure layout merge, hierarchy/breadcrumb resolution, and effect-checked workspace orchestration." "NGJ v0.3 (--target=java25)" {
                modelDtos = component "Domain Model & JsonCodec" "Value records, enums, and reflectionless @derive(JsonCodec) DTOs." "NGJ record / enum"
                layoutEngine = component "Pure Layout & Hierarchy Engine" "Preserves manual coordinates, computes fallback layout, resolves zoom breadcrumbs and filters." "NGJ pure effects()"
                workspaceBridge = component "Adapter Boundary Bridge" "Declares @java_adapter extern fn bindings with FsRead, FsWrite, Clock effects." "NGJ @java_adapter"
                workspaceService = component "Workspace Service" "Orchestrates DSL preview, save, layout persistence, and reset flows." "NGJ effects(FsRead, FsWrite, Clock)"

                workspaceService -> layoutEngine "Merges layout & builds graph views"
                workspaceService -> workspaceBridge "Invokes host adapters"
                layoutEngine -> modelDtos "Transforms snapshots to graph DTOs"
            }

            hostAdapters = container "Structurizr Host Adapters (:host-adapters)" "Trusted boundary wrapping structurizr-dsl, structurizr-client, structurizr-inspection, and confined file I/O." "Java 25, Structurizr 6.2"

            webStudio -> localServer "Sends JSON-RPC preview/save/layout calls & receives push updates" "HTTP / WebSocket"
            localServer -> ngjCore "Invokes compiled NGJ service entrypoints" "JVM Direct Call"
            ngjCore -> hostAdapters "Calls static bridge methods via @java_adapter" "JSON / Primitive Boundary"
            hostAdapters -> gitRepo "Reads/writes workspace.dsl and workspace.json" "Confined File I/O"
            localServer -> gitRepo "Watches docs/architecture for external edits" "NIO WatchService"
        }

        developer -> chaldeas "Designs architecture visually and in DSL"
        developer -> chaldeas.webStudio "Uses Studio Canvas & Monaco Editor" "HTTPS / localhost"
        aiAgent -> gitRepo "Edits workspace.dsl, specs, and ADRs" "Git / Local FS"
        aiAgent -> chaldeas.localServer "Validates DSL & collaborates via MCP / ACP (Phase 3)" "MCP / ACP"
    }

    views {
        systemContext chaldeas "SystemContext" "Chaldeas System Context" {
            include *
            autoLayout lr
        }

        container chaldeas "Containers" "Chaldeas Single-JVM + Web Studio Containers" {
            include *
            autoLayout tb
        }

        component chaldeas.ngjCore "CoreComponents" "NGJ Domain Core (:core) Components" {
            include *
            autoLayout lr
        }

        styles {
            element "Person" {
                shape Person
                background #0f766e
                color #ffffff
            }
            element "Software System" {
                background #1d4ed8
                color #ffffff
            }
            element "External" {
                background #475569
                color #ffffff
            }
            element "Container" {
                background #2563eb
                color #ffffff
            }
            element "WebBrowser" {
                shape WebBrowser
                background #0284c7
                color #ffffff
            }
            element "Component" {
                background #0369a1
                color #ffffff
            }
        }
    }
}
