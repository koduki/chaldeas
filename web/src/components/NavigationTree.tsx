import { useState } from 'react';
import type { DocsCatalog, DocSummary, ViewSummary } from '../types';

interface NavigationTreeProps {
  views: ViewSummary[];
  catalog: DocsCatalog | null;
  activeTarget:
    | { kind: 'view'; key: string }
    | { kind: 'doc'; path: string };
  onSelectView: (viewKey: string) => void;
  onSelectDoc: (docPath: string) => void;
}

function adrStatusClass(status: string): string {
  const normalized = status.trim().toLowerCase();
  if (normalized === 'accepted') return 'status-accepted';
  if (normalized === 'proposed') return 'status-proposed';
  if (normalized === 'superseded' || normalized === 'deprecated') return 'status-superseded';
  return 'status-neutral';
}

export function NavigationTree({
  views,
  catalog,
  activeTarget,
  onSelectView,
  onSelectDoc
}: NavigationTreeProps) {
  const [openSections, setOpenSections] = useState({
    views: true,
    specs: true,
    adrs: true
  });

  const toggle = (section: keyof typeof openSections) => {
    setOpenSections((prev) => ({ ...prev, [section]: !prev[section] }));
  };

  const designDocs: DocSummary[] = [
    ...(catalog?.overviewDocs ?? []),
    ...(catalog?.specs ?? [])
  ];
  const adrDocs: DocSummary[] = catalog?.adrs ?? [];

  return (
    <nav className="nav-tree" aria-label="Architecture and Documentation Navigation">
      <section className="nav-tree-section">
        <button
          type="button"
          className="nav-tree-heading"
          onClick={() => toggle('views')}
          aria-expanded={openSections.views}
        >
          <span>{openSections.views ? '▾' : '▸'} Architecture Views</span>
          <span className="nav-tree-count">{views.length}</span>
        </button>

        {openSections.views && (
          <ul className="nav-tree-list">
            {views.map((view) => {
              const isActive = activeTarget.kind === 'view' && activeTarget.key === view.key;
              return (
                <li key={view.key}>
                  <button
                    type="button"
                    className={`nav-tree-item ${isActive ? 'is-active' : ''}`}
                    onClick={() => onSelectView(view.key)}
                  >
                    <span className="nav-tree-item-main">{view.title || view.key}</span>
                    <span className="nav-tree-badge">{view.viewType}</span>
                  </button>
                </li>
              );
            })}
          </ul>
        )}
      </section>

      <section className="nav-tree-section">
        <button
          type="button"
          className="nav-tree-heading"
          onClick={() => toggle('specs')}
          aria-expanded={openSections.specs}
        >
          <span>{openSections.specs ? '▾' : '▸'} Design Docs</span>
          <span className="nav-tree-count">{designDocs.length}</span>
        </button>

        {openSections.specs && (
          <ul className="nav-tree-list">
            {designDocs.map((doc) => {
              const isActive = activeTarget.kind === 'doc' && activeTarget.path === doc.path;
              return (
                <li key={doc.path}>
                  <button
                    type="button"
                    className={`nav-tree-item ${isActive ? 'is-active' : ''}`}
                    onClick={() => onSelectDoc(doc.path)}
                    title={doc.path}
                  >
                    <span className="nav-tree-item-main">{doc.title}</span>
                    {doc.embeddedViews.length > 0 && (
                      <span className="nav-tree-badge">{doc.embeddedViews.length} C4</span>
                    )}
                  </button>
                </li>
              );
            })}
            {designDocs.length === 0 && (
              <li className="nav-tree-empty">No specs under docs/specs/</li>
            )}
          </ul>
        )}
      </section>

      <section className="nav-tree-section">
        <button
          type="button"
          className="nav-tree-heading"
          onClick={() => toggle('adrs')}
          aria-expanded={openSections.adrs}
        >
          <span>{openSections.adrs ? '▾' : '▸'} Decision Log (ADR)</span>
          <span className="nav-tree-count">{adrDocs.length}</span>
        </button>

        {openSections.adrs && (
          <ul className="nav-tree-list">
            {adrDocs.map((doc) => {
              const isActive = activeTarget.kind === 'doc' && activeTarget.path === doc.path;
              const status = doc.adr?.status || 'Unknown';
              return (
                <li key={doc.path}>
                  <button
                    type="button"
                    className={`nav-tree-item ${isActive ? 'is-active' : ''}`}
                    onClick={() => onSelectDoc(doc.path)}
                    title={doc.path}
                  >
                    <span className="nav-tree-item-main">{doc.title}</span>
                    <span className={`adr-status-pill ${adrStatusClass(status)}`}>{status}</span>
                  </button>
                </li>
              );
            })}
            {adrDocs.length === 0 && (
              <li className="nav-tree-empty">No ADRs under docs/adr/</li>
            )}
          </ul>
        )}
      </section>
    </nav>
  );
}
