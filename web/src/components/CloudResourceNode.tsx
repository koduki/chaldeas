import { Handle, Position, type Node, type NodeProps } from '@xyflow/react';
import { resolveCloudIcon } from '../icons/cloudIcons';
import type { GraphNode } from '../types';

export type CloudFlowNodeData = {
  graphNode: GraphNode;
  onZoomIn?: (viewKey: string) => void;
  adrPaths?: string[];
  onSelectAdrs?: (paths: string[]) => void;
};

export type CloudFlowNode = Node<CloudFlowNodeData, 'cloudNode'>;

export function CloudResourceNode({ data, selected }: NodeProps<CloudFlowNode>) {
  const { graphNode, onZoomIn, adrPaths, onSelectAdrs } = data;
  const resolved = resolveCloudIcon(graphNode);
  const isExternal = graphNode.tags.some((t) => t.toLowerCase() === 'external');
  const instancesCount = graphNode.instances.trim();
  const showInstances = instancesCount !== '' && instancesCount !== '1';
  const accentColor = graphNode.stroke || resolved.badgeColor;

  return (
    <div
      className={`cloud-node ${isExternal ? 'is-external' : ''} ${selected ? 'is-selected' : ''}`}
      data-element-id={graphNode.id}
      data-drilldown={graphNode.drilldownViewKey ?? ''}
      style={{
        borderTopColor: accentColor,
        borderColor: selected ? undefined : accentColor
      }}
    >
      <Handle type="target" position={Position.Top} id="top" />
      <Handle type="target" position={Position.Left} id="left" />

      <div className="cloud-node-header">
        <div className="cloud-icon-box" style={{ borderColor: accentColor }}>
          {resolved.iconUrl ? (
            <img src={resolved.iconUrl} alt="" className="cloud-icon-img" />
          ) : (
            resolved.svg
          )}
        </div>

        <div className="cloud-node-meta-col">
          <div className="cloud-node-badges">
            <span className="cloud-provider-tag" style={{ color: accentColor }}>
              {resolved.provider || graphNode.kind}
            </span>
            {showInstances && (
              <span
                className="cloud-instance-badge"
                title={`${instancesCount} instances`}
                style={{ backgroundColor: accentColor }}
              >
                ×{instancesCount}
              </span>
            )}
          </div>
          <div className="cloud-node-title">{graphNode.name}</div>
        </div>
      </div>

      {graphNode.technology && (
        <div className="cloud-node-tech">[{graphNode.technology}]</div>
      )}

      {graphNode.description && (
        <div className="cloud-node-desc">{graphNode.description}</div>
      )}

      <div className="cloud-node-actions">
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

      <Handle type="source" position={Position.Bottom} id="bottom" />
      <Handle type="source" position={Position.Right} id="right" />
    </div>
  );
}
