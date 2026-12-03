import { Handle, Position, type Node, type NodeProps } from '@xyflow/react';
import { resolveCloudIcon } from '../icons/cloudIcons';
import type { GraphNode, VisualMode } from '../types';

export type DeploymentGroupNodeData = {
  graphNode: GraphNode;
  visualMode: VisualMode;
  onZoomIn?: (viewKey: string) => void;
  adrPaths?: string[];
  onSelectAdrs?: (paths: string[]) => void;
};

export type DeploymentGroupFlowNode = Node<DeploymentGroupNodeData, 'deploymentGroupNode'>;

function normalizeBorderStyle(borderStyle: string): 'dashed' | 'dotted' | 'solid' {
  const normalized = borderStyle.toLowerCase();
  if (normalized === 'dashed') return 'dashed';
  if (normalized === 'dotted') return 'dotted';
  return 'solid';
}

export function DeploymentGroupNode({ data, selected }: NodeProps<DeploymentGroupFlowNode>) {
  const { graphNode, visualMode, onZoomIn, adrPaths, onSelectAdrs } = data;
  const resolved = resolveCloudIcon(graphNode);
  const instancesCount = graphNode.instances.trim();
  const showInstances = instancesCount !== '' && instancesCount !== '1';
  const strokeColor = graphNode.stroke || (visualMode === 'cloud' ? resolved.badgeColor : '#64748b');
  const borderStyle = normalizeBorderStyle(graphNode.borderStyle || 'dashed');

  return (
    <div
      className={`deployment-group-node mode-${visualMode} ${selected ? 'is-selected' : ''}`}
      data-element-id={graphNode.id}
      style={{
        borderColor: selected ? '#1d4ed8' : strokeColor,
        borderStyle,
        backgroundColor:
          visualMode === 'cloud' && graphNode.background
            ? `${graphNode.background}18`
            : 'rgba(248, 247, 243, 0.58)'
      }}
    >
      <Handle type="target" position={Position.Top} id="top" />
      <Handle type="target" position={Position.Left} id="left" />

      <div className="deployment-group-header">
        <div className="deployment-group-title-row">
          {visualMode === 'cloud' && (
            <span className="deployment-group-icon" style={{ borderColor: strokeColor }}>
              {resolved.iconUrl ? (
                <img src={resolved.iconUrl} alt="" className="cloud-icon-img" />
              ) : (
                resolved.svg
              )}
            </span>
          )}
          <span className="deployment-group-title">{graphNode.name}</span>
          {graphNode.technology && (
            <span className="deployment-group-tech">[{graphNode.technology}]</span>
          )}
          {showInstances && (
            <span
              className="cloud-instance-badge"
              style={{ backgroundColor: strokeColor }}
              title={`${instancesCount} instances`}
            >
              ×{instancesCount}
            </span>
          )}
        </div>

        <div className="deployment-group-actions">
          {adrPaths && adrPaths.length > 0 && (
            <button
              type="button"
              className="node-adr-pill"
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

      <Handle type="source" position={Position.Bottom} id="bottom" />
      <Handle type="source" position={Position.Right} id="right" />
    </div>
  );
}
