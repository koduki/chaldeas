import { useCallback, useEffect, useState, type MouseEvent as ReactMouseEvent } from 'react';
import {
  BaseEdge,
  EdgeLabelRenderer,
  getSmoothStepPath,
  useReactFlow,
  type Edge,
  type EdgeProps
} from '@xyflow/react';
import type { Point } from '../types';

export type WaypointEdgeData = {
  vertices: Point[];
  labelText?: string;
  readOnly?: boolean;
  onUpdateVertices?: (edgeId: string, vertices: Point[]) => void;
};

export type WaypointEdge = Edge<WaypointEdgeData, 'waypointEdge'>;

function buildPolylinePath(points: Point[]): { path: string; labelX: number; labelY: number } {
  if (points.length === 0) {
    return { path: '', labelX: 0, labelY: 0 };
  }
  const commands = points.map((p, i) => `${i === 0 ? 'M' : 'L'} ${p.x} ${p.y}`);
  const path = commands.join(' ');

  // Place label at midpoint of the segment nearest the middle of total polyline length
  let totalLen = 0;
  const segLens: number[] = [];
  for (let i = 0; i < points.length - 1; i++) {
    const dx = points[i + 1].x - points[i].x;
    const dy = points[i + 1].y - points[i].y;
    const len = Math.hypot(dx, dy);
    segLens.push(len);
    totalLen += len;
  }

  let target = totalLen / 2;
  for (let i = 0; i < segLens.length; i++) {
    if (target <= segLens[i] || i === segLens.length - 1) {
      const ratio = segLens[i] > 0 ? target / segLens[i] : 0.5;
      return {
        path,
        labelX: points[i].x + (points[i + 1].x - points[i].x) * ratio,
        labelY: points[i].y + (points[i + 1].y - points[i].y) * ratio
      };
    }
    target -= segLens[i];
  }

  return { path, labelX: points[0].x, labelY: points[0].y };
}

export function EditableWaypointEdge(props: EdgeProps<WaypointEdge>) {
  const {
    id,
    sourceX,
    sourceY,
    targetX,
    targetY,
    sourcePosition,
    targetPosition,
    markerEnd,
    style,
    selected,
    data
  } = props;

  const { screenToFlowPosition } = useReactFlow();
  const externalVertices = data?.vertices ?? [];
  const readOnly = Boolean(data?.readOnly);
  const onUpdateVertices = data?.onUpdateVertices;
  const labelText = data?.labelText;

  const [dragVertices, setDragVertices] = useState<Point[] | null>(null);
  const activeVertices = dragVertices ?? externalVertices;

  useEffect(() => {
    setDragVertices(null);
  }, [externalVertices]);

  let edgePath: string;
  let labelX: number;
  let labelY: number;

  const fullPoints: Point[] = [
    { x: sourceX, y: sourceY },
    ...activeVertices,
    { x: targetX, y: targetY }
  ];

  if (activeVertices.length === 0) {
    const [smoothPath, lx, ly] = getSmoothStepPath({
      sourceX,
      sourceY,
      sourcePosition,
      targetX,
      targetY,
      targetPosition
    });
    edgePath = smoothPath;
    labelX = lx;
    labelY = ly;
  } else {
    const poly = buildPolylinePath(fullPoints);
    edgePath = poly.path;
    labelX = poly.labelX;
    labelY = poly.labelY;
  }

  const handleInsertWaypoint = useCallback(
    (insertIndex: number, point: Point, ev: ReactMouseEvent) => {
      ev.stopPropagation();
      ev.preventDefault();
      if (readOnly || !onUpdateVertices) return;
      const next = [...activeVertices];
      next.splice(insertIndex, 0, { x: Math.round(point.x), y: Math.round(point.y) });
      onUpdateVertices(id, next);
    },
    [id, activeVertices, readOnly, onUpdateVertices]
  );

  const handleRemoveWaypoint = useCallback(
    (vertexIndex: number, ev: ReactMouseEvent) => {
      ev.stopPropagation();
      ev.preventDefault();
      if (readOnly || !onUpdateVertices) return;
      const next = activeVertices.filter((_, idx) => idx !== vertexIndex);
      onUpdateVertices(id, next);
    },
    [id, activeVertices, readOnly, onUpdateVertices]
  );

  const startDragVertex = useCallback(
    (vertexIndex: number, ev: React.PointerEvent<SVGCircleElement>) => {
      if (readOnly || !onUpdateVertices) return;
      ev.stopPropagation();
      ev.preventDefault();

      let latest = [...activeVertices];
      setDragVertices(latest);

      const handleMove = (moveEv: PointerEvent) => {
        const flowPos = screenToFlowPosition({ x: moveEv.clientX, y: moveEv.clientY });
        latest = latest.map((v, idx) =>
          idx === vertexIndex
            ? { x: Math.round(flowPos.x), y: Math.round(flowPos.y) }
            : v
        );
        setDragVertices(latest);
      };

      const handleUp = () => {
        window.removeEventListener('pointermove', handleMove);
        window.removeEventListener('pointerup', handleUp);
        setDragVertices(null);
        onUpdateVertices(id, latest);
      };

      window.addEventListener('pointermove', handleMove);
      window.addEventListener('pointerup', handleUp);
    },
    [id, activeVertices, readOnly, onUpdateVertices, screenToFlowPosition]
  );

  return (
    <>
      <BaseEdge
        id={id}
        path={edgePath}
        markerEnd={markerEnd}
        interactionWidth={18}
        style={{
          ...style,
          stroke: selected ? '#1d4ed8' : style?.stroke ?? '#64748b',
          strokeWidth: selected ? 2.25 : style?.strokeWidth ?? 1.75
        }}
      />

      {selected && !readOnly && (
        <g className="waypoint-handles-layer">
          {activeVertices.map((vertex, idx) => (
            <circle
              key={`wp-${idx}`}
              cx={vertex.x}
              cy={vertex.y}
              r={6}
              className="waypoint-handle"
              onPointerDown={(ev) => startDragVertex(idx, ev)}
              onDoubleClick={(ev) => handleRemoveWaypoint(idx, ev)}
            >
              <title>Drag waypoint · Double-click to remove</title>
            </circle>
          ))}

          {activeVertices.length === 0 ? (
            <g
              className="waypoint-add-handle"
              transform={`translate(${labelX}, ${labelY - 18})`}
              onClick={(ev) => handleInsertWaypoint(0, { x: labelX, y: labelY }, ev)}
            >
              <circle r={7} className="waypoint-add-circle" />
              <text textAnchor="middle" dy="3.5" className="waypoint-add-plus">
                +
              </text>
              <title>Click to add waypoint</title>
            </g>
          ) : (
            fullPoints.slice(0, -1).map((pt, segIdx) => {
              const nextPt = fullPoints[segIdx + 1];
              const midX = (pt.x + nextPt.x) / 2;
              const midY = (pt.y + nextPt.y) / 2;
              return (
                <g
                  key={`add-${segIdx}`}
                  className="waypoint-add-handle"
                  transform={`translate(${midX}, ${midY})`}
                  onClick={(ev) => handleInsertWaypoint(segIdx, { x: midX, y: midY }, ev)}
                >
                  <circle r={5.5} className="waypoint-add-circle" />
                  <text textAnchor="middle" dy="3" className="waypoint-add-plus">
                    +
                  </text>
                  <title>Add waypoint on segment</title>
                </g>
              );
            })
          )}
        </g>
      )}

      {labelText && (
        <EdgeLabelRenderer>
          <div
            className={`edge-label-pill ${selected ? 'is-selected' : ''}`}
            style={{
              transform: `translate(-50%, -50%) translate(${labelX}px, ${labelY}px)`
            }}
          >
            {labelText}
          </div>
        </EdgeLabelRenderer>
      )}
    </>
  );
}
