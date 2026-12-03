import { useEffect, useState } from 'react';
import mermaid from 'mermaid';

interface MermaidBlockProps {
  code: string;
}

let initialized = false;
let idCounter = 0;

function ensureMermaidInit() {
  if (initialized) return;
  mermaid.initialize({
    startOnLoad: false,
    securityLevel: 'strict',
    theme: 'base',
    themeVariables: {
      background: '#ffffff',
      primaryColor: '#eff6ff',
      primaryBorderColor: '#1d4ed8',
      primaryTextColor: '#0f172a',
      lineColor: '#475569',
      secondaryColor: '#f8fafc',
      tertiaryColor: '#f0fdfa',
      fontFamily: 'Inter, -apple-system, BlinkMacSystemFont, sans-serif'
    }
  });
  initialized = true;
}

export function MermaidBlock({ code }: MermaidBlockProps) {
  const [svg, setSvg] = useState<string>('');
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    let cancelled = false;
    const renderId = `chaldeas-mmd-${++idCounter}`;

    async function render() {
      try {
        ensureMermaidInit();
        setError(null);
        const result = await mermaid.render(renderId, code.trim());
        if (!cancelled) {
          setSvg(result.svg);
        }
      } catch (err) {
        if (!cancelled) {
          setError(err instanceof Error ? err.message : String(err));
          setSvg('');
        }
      } finally {
        const stray = document.getElementById(`d${renderId}`);
        stray?.remove();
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
          <span className="diagram-block-badge">Mermaid</span>
          <span className="diagram-error-label">Render error: {error}</span>
        </div>
        <pre className="diagram-raw-code">{code}</pre>
      </div>
    );
  }

  return (
    <div className="diagram-block">
      <div className="diagram-block-header">
        <span className="diagram-block-badge">Mermaid Diagram</span>
      </div>
      {svg ? (
        <div className="diagram-svg-surface" dangerouslySetInnerHTML={{ __html: svg }} />
      ) : (
        <div className="diagram-loading">Rendering Mermaid diagram…</div>
      )}
    </div>
  );
}
