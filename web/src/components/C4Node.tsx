import { Handle, Position, type Node, type NodeProps } from '@xyflow/react';
import type { GraphNode } from '../types';

export type C4FlowNodeData = {
  graphNode: GraphNode;
  onZoomIn?: (viewKey: string) => void;
  adrPaths?: string[];
  onSelectAdrs?: (paths: string[]) => void;
};

export type C4FlowNode = Node<C4FlowNodeData, 'c4Node'>;

export function C4Node({ data, selected }: NodeProps<C4FlowNode>) {
  const { graphNode, onZoomIn, adrPaths, onSelectAdrs } = data;
  const kindClass = `kind-${graphNode.kind.toLowerCase()}`;
  const isExternal = graphNode.tags.some((t) => t.toLowerCase() === 'external');

  return (
    <div
      className={`c4-node ${kindClass} ${isExternal ? 'is-external' : ''} ${selected ? 'is-selected' : ''}`}
      data-element-id={graphNode.id}
      data-drilldown={graphNode.drilldownViewKey ?? ''}
    >
      <Handle type="target" position={Position.Top} id="top" />
      <Handle type="target" position={Position.Left} id="left" />

      <div className="c4-node-meta">
        <span className="c4-kind-label">
          {isExternal ? `${graphNode.kind} · External` : graphNode.kind}
        </span>
        <div className="c4-node-actions">
          {adrPaths && adrPaths.length > 0 && (
            <button
              type="button"
              className="node-adr-pill"
              title={`Open linked ADR (${adrPaths[0]})`}
              onClick={(ev) => {
                ev.stopPropagation();
                onSelectAdrs?.(adrPaths);
              }}
            >
              ADR ({adrPaths.length})
            </button>
          )}
          {graphNode.drilldownViewKey && (
            <button
              type="button"
              className="c4-drilldown-pill"
              title={`Zoom into ${graphNode.drilldownViewKey}`}
              onClick={(ev) => {
                ev.stopPropagation();
                onZoomIn?.(graphNode.drilldownViewKey!);
              }}
            >
              Zoom ↗
            </button>
          )}
        </div>
      </div>

      <div className="c4-node-title">{graphNode.name}</div>

      {graphNode.technology && (
        <div className="c4-node-tech">[{graphNode.technology}]</div>
      )}

      {graphNode.description && (
        <div className="c4-node-desc">{graphNode.description}</div>
      )}

      <div className="c4-node-footer">
        <span>{graphNode.manualLayout ? 'Pinned layout' : 'Auto layout'}</span>
        <span>{graphNode.drilldownViewKey ? 'Double-click to zoom' : graphNode.id}</span>
      </div>

      <Handle type="source" position={Position.Bottom} id="bottom" />
      <Handle type="source" position={Position.Right} id="right" />
    </div>
  );
}
