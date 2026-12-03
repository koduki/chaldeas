import { useEffect, useMemo, useState } from 'react';
import { ReactFlowProvider } from '@xyflow/react';
import type { GraphView, VisualMode } from '../types';
import { StudioCanvas } from './StudioCanvas';

interface LiveC4EmbedProps {
  viewKey: string;
  defaultTheme?: string;
  height?: string;
  graphs: GraphView[];
  adrPathsByElement?: Map<string, string[]>;
  onOpenInStudio: (viewKey: string, mode: VisualMode) => void;
  onOpenDoc?: (docPath: string) => void;
}

export function LiveC4Embed({
  viewKey,
  defaultTheme = 'c4',
  height,
  graphs,
  adrPathsByElement,
  onOpenInStudio,
  onOpenDoc
}: LiveC4EmbedProps) {
  const initialMode: VisualMode = defaultTheme.trim().toLowerCase() === 'cloud' ? 'cloud' : 'c4';
  const [localViewKey, setLocalViewKey] = useState(viewKey);
  const [visualMode, setVisualMode] = useState<VisualMode>(initialMode);

  useEffect(() => {
    setLocalViewKey(viewKey);
  }, [viewKey]);

  useEffect(() => {
    setVisualMode(defaultTheme.trim().toLowerCase() === 'cloud' ? 'cloud' : 'c4');
  }, [defaultTheme]);

  const activeGraph = useMemo(() => {
    const exact = graphs.find((g) => g.key.toLowerCase() === localViewKey.toLowerCase());
    if (exact) return exact;
    return graphs.find((g) => g.key.toLowerCase() === viewKey.toLowerCase()) ?? null;
  }, [graphs, localViewKey, viewKey]);

  const parsedHeight = height && /^\d+$/.test(height.trim()) ? Number(height.trim()) : 420;

  if (!activeGraph) {
    return (
      <div className="live-embed-card live-embed-missing">
        <div className="live-embed-header">
          <span className="live-embed-badge">Live C4 Embed</span>
          <strong>{viewKey}</strong>
        </div>
        <p className="live-embed-missing-msg">
          View <code>{viewKey}</code> was not found in the active Structurizr workspace.
        </p>
      </div>
    );
  }

  return (
    <div className="live-embed-card">
      <div className="live-embed-header">
        <div className="live-embed-title-area">
          <span className="live-embed-badge">Live C4</span>
          <div className="live-embed-breadcrumbs">
            {activeGraph.breadcrumbs.map((crumb, idx) => (
              <span key={crumb.viewKey} className="breadcrumb-item">
                {idx > 0 && <span className="breadcrumb-sep">/</span>}
                <button
                  type="button"
                  className={`breadcrumb-btn ${crumb.viewKey === activeGraph.key ? 'is-current' : ''}`}
                  onClick={() => setLocalViewKey(crumb.viewKey)}
                >
                  {crumb.label}
                </button>
              </span>
            ))}
          </div>
          {localViewKey.toLowerCase() !== viewKey.toLowerCase() && (
            <button
              type="button"
              className="live-embed-reset-btn"
              onClick={() => setLocalViewKey(viewKey)}
            >
              Reset ({viewKey})
            </button>
          )}
        </div>

        <div className="live-embed-controls">
          <div className="visual-mode-switch is-compact" role="group" aria-label="Visual Mode">
            <button
              type="button"
              className={`visual-mode-btn ${visualMode === 'c4' ? 'is-active' : ''}`}
              onClick={() => setVisualMode('c4')}
            >
              Strict C4
            </button>
            <button
              type="button"
              className={`visual-mode-btn ${visualMode === 'cloud' ? 'is-active' : ''}`}
              onClick={() => setVisualMode('cloud')}
            >
              Rich Cloud
            </button>
          </div>

          <button
            type="button"
            className="live-embed-studio-btn"
            onClick={() => onOpenInStudio(activeGraph.key, visualMode)}
          >
            Open in Studio ↗
          </button>
        </div>
      </div>

      <div className="live-embed-canvas" style={{ height: `${Math.max(300, parsedHeight)}px` }}>
        <ReactFlowProvider>
          <StudioCanvas
            graph={activeGraph}
            visualMode={visualMode}
            readOnly
            compact
            adrPathsByElement={adrPathsByElement}
            onZoomIn={(nextKey) => setLocalViewKey(nextKey)}
            onOpenAdrs={(paths) => {
              if (paths.length > 0 && onOpenDoc) {
                onOpenDoc(paths[0]);
              }
            }}
          />
        </ReactFlowProvider>
      </div>
    </div>
  );
}
