import { isValidElement, useMemo, type ReactNode } from 'react';
import ReactMarkdown, { type Components } from 'react-markdown';
import remarkGfm from 'remark-gfm';
import { remarkC4Embed } from '../markdown/remarkC4Embed';
import type { DocDocument, DocsCatalog, GraphView, VisualMode } from '../types';
import { D2Block } from './D2Block';
import { LiveC4Embed } from './LiveC4Embed';
import { MermaidBlock } from './MermaidBlock';

interface MarkdownLiveViewerProps {
  doc: DocDocument;
  catalog: DocsCatalog | null;
  graphs: GraphView[];
  adrPathsByElement?: Map<string, string[]>;
  onSelectDoc: (docPath: string) => void;
  onSelectView: (viewKey: string, visualMode?: VisualMode) => void;
  onEditInStudio?: (docPath: string) => void;
}

function extractText(node: ReactNode): string {
  if (typeof node === 'string' || typeof node === 'number') {
    return String(node);
  }
  if (Array.isArray(node)) {
    return node.map(extractText).join('');
  }
  if (isValidElement<{ children?: ReactNode }>(node)) {
    return extractText(node.props.children);
  }
  return '';
}

function adrStatusClass(status: string): string {
  const normalized = status.trim().toLowerCase();
  if (normalized === 'accepted') return 'status-accepted';
  if (normalized === 'proposed') return 'status-proposed';
  if (normalized === 'superseded' || normalized === 'deprecated') return 'status-superseded';
  return 'status-neutral';
}

function resolveAdrDocPath(adrRef: string, catalog: DocsCatalog | null): string | null {
  if (!catalog) return null;
  const target = adrRef.trim().toLowerCase();
  const digits = target.replace(/^adr-?/i, '');
  const hit = catalog.adrs.find((a) => {
    const id = a.adr?.adrId.toLowerCase() ?? '';
    return id === target || a.path.toLowerCase().includes(digits);
  });
  return hit?.path ?? null;
}

export function MarkdownLiveViewer({
  doc,
  catalog,
  graphs,
  adrPathsByElement,
  onSelectDoc,
  onSelectView,
  onEditInStudio
}: MarkdownLiveViewerProps) {
  const markdownComponents = useMemo(() => {
    const custom: Components & Record<string, React.ComponentType<Record<string, unknown>>> = {
      pre({ children }) {
        if (isValidElement<{ className?: string; children?: ReactNode }>(children)) {
          const cls = children.props.className || '';
          const raw = extractText(children.props.children);
          if (cls.includes('language-mermaid')) {
            return <MermaidBlock code={raw} />;
          }
          if (cls.includes('language-d2')) {
            return <D2Block code={raw} />;
          }
        }
        return <pre>{children}</pre>;
      },
      'c4-view-embed': (props: Record<string, unknown>) => {
        const viewKey = String(props['data-view-key'] ?? '');
        const theme = String(props['data-theme'] ?? 'c4');
        const height = String(props['data-height'] ?? '');
        return (
          <LiveC4Embed
            viewKey={viewKey}
            defaultTheme={theme}
            height={height}
            graphs={graphs}
            adrPathsByElement={adrPathsByElement}
            onOpenInStudio={(key, mode) => onSelectView(key, mode)}
            onOpenDoc={onSelectDoc}
          />
        );
      }
    };
    return custom as Components;
  }, [adrPathsByElement, graphs, onSelectDoc, onSelectView]);

  return (
    <article className="doc-reader-container">
      <div className="doc-reader-topbar">
        <div className="doc-reader-path-group">
          <span className="doc-category-pill">{doc.category.toUpperCase()}</span>
          <code className="doc-path-label">{doc.path}</code>
        </div>
        {onEditInStudio && (
          <button
            type="button"
            className="doc-edit-studio-btn"
            onClick={() => onEditInStudio(doc.path)}
          >
            Edit Markdown in Studio
          </button>
        )}
      </div>

      {doc.adr && (
        <section className="adr-lifecycle-banner" aria-label="ADR Metadata">
          <div className="adr-banner-head">
            <span className="adr-id-chip">{doc.adr.adrId}</span>
            <span className={`adr-status-pill ${adrStatusClass(doc.adr.status)}`}>
              {doc.adr.status}
            </span>
            {doc.adr.date && <span className="adr-date-meta">Date: {doc.adr.date}</span>}
          </div>

          <div className="adr-links-grid">
            {doc.adr.supersedes.length > 0 && (
              <div className="adr-link-group">
                <span className="adr-link-label">Supersedes:</span>
                {doc.adr.supersedes.map((ref) => {
                  const targetPath = resolveAdrDocPath(ref, catalog);
                  return targetPath ? (
                    <button
                      key={`sup-${ref}`}
                      type="button"
                      className="adr-cross-link"
                      onClick={() => onSelectDoc(targetPath)}
                    >
                      {ref}
                    </button>
                  ) : (
                    <span key={`sup-${ref}`} className="adr-static-chip">
                      {ref}
                    </span>
                  );
                })}
              </div>
            )}

            {doc.adr.supersededBy.length > 0 && (
              <div className="adr-link-group">
                <span className="adr-link-label">Superseded By:</span>
                {doc.adr.supersededBy.map((ref) => {
                  const targetPath = resolveAdrDocPath(ref, catalog);
                  return targetPath ? (
                    <button
                      key={`by-${ref}`}
                      type="button"
                      className="adr-cross-link is-highlight"
                      onClick={() => onSelectDoc(targetPath)}
                    >
                      {ref}
                    </button>
                  ) : (
                    <span key={`by-${ref}`} className="adr-static-chip">
                      {ref}
                    </span>
                  );
                })}
              </div>
            )}

            {doc.adr.relatedViews.length > 0 && (
              <div className="adr-link-group">
                <span className="adr-link-label">Related Views:</span>
                {doc.adr.relatedViews.map((viewKey) => (
                  <button
                    key={`rv-${viewKey}`}
                    type="button"
                    className="adr-cross-link"
                    onClick={() => onSelectView(viewKey)}
                  >
                    {viewKey} ↗
                  </button>
                ))}
              </div>
            )}

            {doc.adr.relatedElements.length > 0 && (
              <div className="adr-link-group">
                <span className="adr-link-label">Elements:</span>
                {doc.adr.relatedElements.map((el) => (
                  <code key={`el-${el}`} className="adr-static-chip">
                    {el}
                  </code>
                ))}
              </div>
            )}
          </div>
        </section>
      )}

      <div className="markdown-body">
        <ReactMarkdown
          remarkPlugins={[remarkGfm, remarkC4Embed]}
          components={markdownComponents}
        >
          {doc.content}
        </ReactMarkdown>
      </div>
    </article>
  );
}
