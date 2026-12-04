workspace "Chaldeas" "Human + AI Agent Git-Local-First Living Documentation Platform" {

    !identifiers hierarchical

    model {
        developer = person "Software Architect / Developer" "Edits Structurizr DSL, drags layouts visually, reviews diffs and ADRs."
        aiAgent = person "AI Coding Agent" "Antigravity CLI, Claude Code, or Gemini CLI collaborating via MCP / ACP." {
            tags "AgentRunner"
        }

        gitRepo = softwareSystem "Local Git Repository" "Stores workspace.dsl, workspace.json, Markdown specs, ADRs, and source code." {
            tags "External,Storage"
        }

        chaldeas = softwareSystem "Chaldeas Platform" "Docs-as-Code Studio and Portal combining C4 diagrams, Markdown specs, ADRs, and AI agents." {
            webStudio = container "Web Studio & Portal" "2-pane / 3-pane interactive editor with React Flow canvas and Monaco DSL editor." "React 19, TypeScript, Vite, React Flow, Monaco" {
                tags "WebBrowser,ReactPWA"
            }

            localServer = container "Local JVM Server (:server)" "Serves SPA assets, HTTP/WebSocket JSON-RPC 2.0 API, file watcher, and localhost security guard." "Java 25, Javalin"

            ngjCore = container "YAME Domain Core (:core)" "Pure layout merge, hierarchy/breadcrumb resolution, and effect-checked workspace orchestration." "YAME v0.3 (--target=java25)" {
                tags "YAME"
                modelDtos = component "Domain Model & JsonCodec" "Value records, enums, and reflectionless @derive(JsonCodec) DTOs." "YAME record / enum"
                layoutEngine = component "Pure Layout & Hierarchy Engine" "Preserves manual coordinates, computes fallback layout, resolves zoom breadcrumbs and filters." "YAME pure effects()"
                workspaceBridge = component "Adapter Boundary Bridge" "Declares @java_adapter extern fn bindings with FsRead, FsWrite, Clock effects." "YAME @java_adapter"
                workspaceService = component "Workspace Service" "Orchestrates DSL preview, save, layout persistence, and reset flows." "YAME effects(FsRead, FsWrite, Clock)"

                workspaceService -> layoutEngine "Merges layout & builds graph views"
                workspaceService -> workspaceBridge "Invokes host adapters"
                layoutEngine -> modelDtos "Transforms snapshots to graph DTOs"
            }

            hostAdapters = container "Structurizr Host Adapters (:host-adapters)" "Trusted boundary wrapping structurizr-dsl, structurizr-client, structurizr-inspection, and confined file I/O." "Java 25, Structurizr 6.2"

            webStudio -> localServer "Sends JSON-RPC preview/save/layout calls & receives push updates" "HTTP / WebSocket"
            localServer -> ngjCore "Invokes compiled YAME service entrypoints" "JVM Direct Call"
            ngjCore -> hostAdapters "Calls static bridge methods via @java_adapter" "JSON / Primitive Boundary"
            hostAdapters -> gitRepo "Reads/writes workspace.dsl and workspace.json" "Confined File I/O"
            localServer -> gitRepo "Watches docs/architecture for external edits" "NIO WatchService"
        }

        developer -> chaldeas "Designs architecture visually and in DSL"
        developer -> chaldeas.webStudio "Uses Studio Canvas & Monaco Editor" "HTTPS / localhost"
        aiAgent -> gitRepo "Edits workspace.dsl, specs, and ADRs" "Git / Local FS"
        aiAgent -> chaldeas.localServer "Validates DSL & collaborates via MCP / ACP (Phase 3)" "MCP / ACP"

        production = deploymentEnvironment "Production" {
            gcpRegion = deploymentNode "GCP Region (asia-northeast1)" "Primary production / cloud devbox region" "Google Cloud" {
                tags "CloudRegion"

                vpc = deploymentNode "chaldeas-vpc" "Isolated virtual private network" "Google Cloud VPC" {
                    tags "VPC"

                    publicSubnet = deploymentNode "public-ingress-subnet" "Edge ingress tier" "Subnet 10.10.0.0/24" {
                        tags "Subnet"
                        lb = infrastructureNode "Cloud Load Balancing" "TLS termination & WebSocket upgrade router" "GCP HTTPS LB" {
                            tags "LoadBalancer"
                        }
                    }

                    appSubnet = deploymentNode "app-compute-subnet" "Stateless runtime & agent execution tier" "Subnet 10.10.1.0/24" {
                        tags "Subnet"
                        cloudRun = deploymentNode "Chaldeas Runtime Pod" "Single-JVM studio server instances" "GCP Cloud Run" {
                            instances "3"
                            tags "CloudRun"
                            serverInst = containerInstance chaldeas.localServer
                            coreInst = containerInstance chaldeas.ngjCore
                        }
                        gkeNode = deploymentNode "Agent Execution Pool" "Isolated ACP/MCP coding agent sandboxes" "GKE Autopilot" {
                            instances "2"
                            tags "GKE"
                            adapterInst = containerInstance chaldeas.hostAdapters
                        }
                    }

                    storageSubnet = deploymentNode "git-storage-subnet" "Persistent Git workspace tier" "Subnet 10.10.2.0/24" {
                        tags "Subnet"
                        repoDisk = infrastructureNode "Git Workspace Volume" "Local/mounted bare & working tree storage" "Persistent SSD" {
                            tags "Storage"
                        }
                    }
                }
            }

            gcpRegion.vpc.publicSubnet.lb -> gcpRegion.vpc.appSubnet.cloudRun.serverInst "Routes HTTP & WebSocket JSON-RPC" "HTTPS/WSS"
            gcpRegion.vpc.appSubnet.gkeNode.adapterInst -> gcpRegion.vpc.storageSubnet.repoDisk "Reads/writes workspace.dsl, workspace.json, Markdown" "NVMe I/O"
        }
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

        component chaldeas.ngjCore "CoreComponents" "YAME Domain Core (:core) Components" {
            include *
            autoLayout lr
        }

        deployment chaldeas "Production" "Production-Detail" "Production Cloud & Network Topology" {
            include *
            autoLayout tb
        }

        dynamic chaldeas "LiveSyncSequence" "300ms Debounced DSL-to-Canvas Sync Loop" {
            chaldeas.webStudio -> chaldeas.localServer "1. Sends dsl/preview JSON-RPC"
            chaldeas.localServer -> chaldeas.ngjCore "2. Invokes previewDsl$Fn"
            chaldeas.ngjCore -> chaldeas.hostAdapters "3. Parses DSL & merges workspace.json"
            autoLayout lr
        }

        theme themes/cloud-icons.json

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
