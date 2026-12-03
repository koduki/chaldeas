import { useEffect, useState } from 'react';
import type { D2 } from '@terrastruct/d2';

interface D2BlockProps {
  code: string;
}

let d2InstancePromise: Promise<D2> | null = null;

function getD2Instance(): Promise<D2> {
  if (!d2InstancePromise) {
    d2InstancePromise = import('@terrastruct/d2').then(({ D2: D2Class }) => new D2Class());
  }
  return d2InstancePromise;
}

export function D2Block({ code }: D2BlockProps) {
  const [svg, setSvg] = useState<string>('');
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;

    async function render() {
      try {
        setError(null);
        const d2 = await getD2Instance();
        const resultSvg = await d2.renderSVG(code.trim(), {
          pad: 24,
          center: true
        });
        if (!cancelled) {
          setSvg(resultSvg);
        }
      } catch (err) {
        if (!cancelled) {
          setError(err instanceof Error ? err.message : String(err));
          setSvg('');
        }
      }
    }

    render();
    return () => {
      cancelled = true;
    };
  }, [code]);

  if (error) {
    return (
      <div className="diagram-block diagram-block-error">
        <div className="diagram-block-header">
          <span className="diagram-block-badge">D2 (WASM)</span>
          <span className="diagram-error-label">Render error: {error}</span>
        </div>
        <pre className="diagram-raw-code">{code}</pre>
      </div>
    );
  }

  return (
    <div className="diagram-block">
      <div className="diagram-block-header">
        <span className="diagram-block-badge">D2 Diagram</span>
      </div>
      {svg ? (
        <div className="diagram-svg-surface" dangerouslySetInnerHTML={{ __html: svg }} />
      ) : (
        <div className="diagram-loading">Rendering D2 diagram (WASM)…</div>
      )}
    </div>
  );
}
