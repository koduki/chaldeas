import { useViewport } from '@xyflow/react';

export interface GuideLines {
  vertical: number[];
  horizontal: number[];
}

interface AlignmentGuidesProps {
  guides: GuideLines;
}

export function AlignmentGuides({ guides }: AlignmentGuidesProps) {
  const { x: tx, y: ty, zoom } = useViewport();

  if (guides.vertical.length === 0 && guides.horizontal.length === 0) {
    return null;
  }

  return (
    <div className="alignment-guides-layer" aria-hidden="true">
      {guides.vertical.map((vx, i) => (
        <div
          key={`v-${i}-${vx}`}
          className="alignment-guide-line is-vertical"
          style={{ left: `${vx * zoom + tx}px` }}
        />
      ))}
      {guides.horizontal.map((hy, i) => (
        <div
          key={`h-${i}-${hy}`}
          className="alignment-guide-line is-horizontal"
          style={{ top: `${hy * zoom + ty}px` }}
        />
      ))}
    </div>
  );
}
