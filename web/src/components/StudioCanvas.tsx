import { useCallback, useEffect, useMemo, useRef } from 'react';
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
  type ReactFlowInstance
} from '@xyflow/react';
import '@xyflow/react/dist/style.css';
import type { GraphView } from '../types';
import { C4Node, type C4FlowNode } from './C4Node';

interface StudioCanvasProps {
  graph: GraphView | null;
  onZoomIn: (viewKey: string) => void;
  onPersistPositions: (viewKey: string, positions: Array<{ id: string; x: number; y: number }>) => void;
}

const nodeTypes = {
  c4Node: C4Node
};

export function StudioCanvas({ graph, onZoomIn, onPersistPositions }: StudioCanvasProps) {
  const [nodes, setNodes, onNodesChange] = useNodesState<C4FlowNode>([]);
  const [edges, setEdges, onEdgesChange] = useEdgesState<Edge>([]);
  const flowInstanceRef = useRef<ReactFlowInstance<C4FlowNode, Edge> | null>(null);
  const lastViewKeyRef = useRef<string>('');

  const mappedNodes: C4FlowNode[] = useMemo(() => {
    if (!graph) return [];
    return graph.nodes.map((n) => ({
      id: n.id,
      type: 'c4Node',
      position: { x: n.x, y: n.y },
      data: {
        graphNode: n,
        onZoomIn
      }
    }));
  }, [graph, onZoomIn]);

  const mappedEdges: Edge[] = useMemo(() => {
    if (!graph) return [];
    return graph.edges.map((e) => {
      const label = e.technology ? `${e.label} [${e.technology}]` : e.label;
      return {
        id: e.id,
        source: e.source,
        target: e.target,
        label,
        type: 'smoothstep',
        animated: false,
        style: { stroke: '#64748b', strokeWidth: 1.75 },
        labelStyle: { fontSize: 11, fontWeight: 500, fill: '#334155' },
        labelBgPadding: [6, 3] as [number, number],
        labelBgBorderRadius: 4,
        labelBgStyle: { fill: 'rgba(255, 255, 255, 0.92)', stroke: '#e3e1d8', strokeWidth: 1 },
        markerEnd: {
          type: MarkerType.ArrowClosed,
          color: '#64748b',
          width: 18,
          height: 18
        }
      };
    });
  }, [graph]);

  useEffect(() => {
    setNodes(mappedNodes);
    setEdges(mappedEdges);

    if (graph && graph.key !== lastViewKeyRef.current) {
      lastViewKeyRef.current = graph.key;
      window.requestAnimationFrame(() => {
        flowInstanceRef.current?.fitView({ padding: 0.2, duration: 220 });
      });
    }
  }, [graph, mappedNodes, mappedEdges, setNodes, setEdges]);

  const handleNodeDoubleClick: NodeMouseHandler<C4FlowNode> = useCallback(
    (_event, node) => {
      const targetKey = node.data.graphNode.drilldownViewKey;
      if (targetKey) {
        onZoomIn(targetKey);
      }
    },
    [onZoomIn]
  );

  const handleNodeDragStop = useCallback(() => {
    if (!graph) return;
    const currentNodes = flowInstanceRef.current?.getNodes() ?? nodes;
    const positions = currentNodes.map((n) => ({
      id: n.id,
      x: Math.round(n.position.x),
      y: Math.round(n.position.y)
    }));
    onPersistPositions(graph.key, positions);
  }, [graph, nodes, onPersistPositions]);

  return (
    <div className="canvas-wrapper">
      <ReactFlow<C4FlowNode, Edge>
        nodes={nodes}
        edges={edges}
        nodeTypes={nodeTypes}
        onNodesChange={onNodesChange}
        onEdgesChange={onEdgesChange}
        onNodeDoubleClick={handleNodeDoubleClick}
        onNodeDragStop={handleNodeDragStop}
        onInit={(instance) => {
          flowInstanceRef.current = instance;
          window.requestAnimationFrame(() => instance.fitView({ padding: 0.2 }));
        }}
        snapToGrid
        snapGrid={[16, 16]}
        fitView
        fitViewOptions={{ padding: 0.2 }}
        proOptions={{ hideAttribution: true }}
      >
        <Background variant={BackgroundVariant.Dots} gap={20} size={1.2} color="#d6d3c8" />
        <Controls position="bottom-right" />
        <MiniMap<C4FlowNode>
          position="top-right"
          pannable
          zoomable
          nodeColor={(n) => {
            const kind = n.data.graphNode.kind.toLowerCase();
            if (kind === 'person') return '#0f766e';
            if (kind === 'softwaresystem') return '#1d4ed8';
            if (kind === 'container') return '#0369a1';
            if (kind === 'component') return '#0e7490';
            return '#64748b';
          }}
          maskColor="rgba(245, 244, 239, 0.72)"
        />
      </ReactFlow>

      <div className="canvas-footer-hint">
        Drag nodes to pin layout in <code>workspace.json</code> · Double-click highlighted elements to zoom in
      </div>
    </div>
  );
}
