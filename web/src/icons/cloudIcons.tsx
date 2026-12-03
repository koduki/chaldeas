import type { ReactNode } from 'react';
import type { GraphNode } from '../types';

export interface ResolvedCloudIcon {
  iconUrl?: string;
  svg?: ReactNode;
  badgeColor: string;
  provider: string;
}

const PERSON_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <circle cx="12" cy="8" r="4" fill="#0f766e" />
    <path d="M4.5 20c0-3.8 3.4-6 7.5-6s7.5 2.2 7.5 6" fill="#14b8a6" />
  </svg>
);

const CLOUD_RUN_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <path fill="#4285F4" d="M4 4h7l5 8-5 8H4l5-8z" />
    <path fill="#1967D2" d="M13 4h7l-5 8 5 8h-7l-4-8z" />
  </svg>
);

const KUBERNETES_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <polygon points="12,2 21,7 21,17 12,22 3,17 3,7" fill="#326CE5" />
    <circle cx="12" cy="12" r="3.5" fill="#ffffff" />
  </svg>
);

const LOAD_BALANCER_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <circle cx="5.5" cy="12" r="2.5" fill="#0f766e" />
    <circle cx="18.5" cy="6" r="2.5" fill="#0f766e" />
    <circle cx="18.5" cy="18" r="2.5" fill="#0f766e" />
    <path d="M8 12h4.5m0 0l4-5m-4 5l4 5" stroke="#0f766e" strokeWidth="2" strokeLinecap="round" />
  </svg>
);

const VPC_SVG = (
  <svg viewBox="0 0 24 24" width="20" height="20" fill="none" aria-hidden="true">
    <rect x="3" y="4" width="18" height="16" rx="3" stroke="#1d4ed8" strokeWidth="2" strokeDasharray="3 2" />
    <rect x="8" y="9" width="8" height="6" rx="1.5" fill="#1d4ed8" />
  </svg>
);

const SUBNET_SVG = (
  <svg viewBox="0 0 24 24" width="20" height="20" fill="none" aria-hidden="true">
    <rect x="3.5" y="5" width="17" height="14" rx="2.5" fill="#eff6ff" stroke="#0284c7" strokeWidth="1.8" strokeDasharray="2.5 2" />
    <circle cx="9" cy="12" r="2" fill="#0284c7" />
    <circle cx="15" cy="12" r="2" fill="#0284c7" />
  </svg>
);

const REGION_SVG = (
  <svg viewBox="0 0 24 24" width="20" height="20" fill="none" aria-hidden="true">
    <circle cx="12" cy="12" r="9" stroke="#334155" strokeWidth="1.8" />
    <ellipse cx="12" cy="12" rx="4.2" ry="9" stroke="#334155" strokeWidth="1.5" />
    <line x1="3" y1="12" x2="21" y2="12" stroke="#334155" strokeWidth="1.5" />
  </svg>
);

const DATABASE_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <ellipse cx="12" cy="6" rx="7.5" ry="3" fill="#0e7490" />
    <path d="M4.5 6v11c0 1.7 3.4 3 7.5 3s7.5-1.3 7.5-3V6c0 1.7-3.4 3-7.5 3S4.5 7.7 4.5 6z" fill="#0891b2" />
  </svg>
);

const QUEUE_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <rect x="3" y="6" width="18" height="12" rx="3" fill="#f59e0b" />
    <path d="M7 10h10M7 14h6" stroke="#ffffff" strokeWidth="2" strokeLinecap="round" />
  </svg>
);

const WEB_APP_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <rect x="3" y="4" width="18" height="16" rx="2.5" fill="#e0f2fe" stroke="#0284c7" strokeWidth="1.8" />
    <line x1="3" y1="8.5" x2="21" y2="8.5" stroke="#0284c7" strokeWidth="1.6" />
    <circle cx="6.2" cy="6.3" r="0.9" fill="#0284c7" />
    <circle cx="9.1" cy="6.3" r="0.9" fill="#0284c7" />
  </svg>
);

const JVM_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <rect x="3" y="3" width="18" height="18" rx="4" fill="#1e293b" />
    <path d="M7.5 16V8l4.5 8V8m3.5 0v5.5a2.2 2.2 0 0 0 2.2 2.2" stroke="#38bdf8" strokeWidth="1.8" strokeLinecap="round" />
  </svg>
);

const AGENT_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <rect x="4" y="6" width="16" height="12" rx="3.5" fill="#0f766e" />
    <circle cx="9.5" cy="12" r="1.6" fill="#ffffff" />
    <circle cx="14.5" cy="12" r="1.6" fill="#ffffff" />
    <path d="M12 3v3" stroke="#0f766e" strokeWidth="2" strokeLinecap="round" />
  </svg>
);

const DEFAULT_BOX_SVG = (
  <svg viewBox="0 0 24 24" width="22" height="22" fill="none" aria-hidden="true">
    <rect x="4" y="5" width="16" height="14" rx="3" fill="#eff6ff" stroke="#1d4ed8" strokeWidth="1.8" />
    <path d="M8 10h8M8 14h5" stroke="#1d4ed8" strokeWidth="1.8" strokeLinecap="round" />
  </svg>
);

export function resolveCloudIcon(node: GraphNode): ResolvedCloudIcon {
  const tagsLower = node.tags.map((t) => t.toLowerCase());
  const hay = `${tagsLower.join(' ')} ${node.technology.toLowerCase()} ${node.name.toLowerCase()}`;

  let provider = 'Cloud';
  if (hay.includes('gcp') || hay.includes('google') || hay.includes('cloud run') || hay.includes('gke') || hay.includes('pub/sub')) {
    provider = 'GCP';
  } else if (hay.includes('aws') || hay.includes('lambda') || hay.includes('ecs') || hay.includes('eks') || hay.includes('s3') || hay.includes('rds') || hay.includes('alb')) {
    provider = 'AWS';
  } else if (hay.includes('oci') || hay.includes('oracle')) {
    provider = 'OCI';
  } else if (hay.includes('kubernetes') || hay.includes('k8s')) {
    provider = 'K8s';
  } else if (hay.includes('ngj') || hay.includes('java') || hay.includes('jvm')) {
    provider = 'JVM';
  }

  if (node.iconUrl && node.iconUrl.trim().length > 0) {
    return {
      iconUrl: node.iconUrl,
      badgeColor: node.stroke || '#1d4ed8',
      provider
    };
  }

  if (node.kind === 'Person') {
    if (hay.includes('agent') || hay.includes('mcp') || hay.includes('acp')) {
      return { svg: AGENT_SVG, badgeColor: '#0f766e', provider: 'AI' };
    }
    return { svg: PERSON_SVG, badgeColor: '#0f766e', provider: 'User' };
  }
  if (hay.includes('vpc')) {
    return { svg: VPC_SVG, badgeColor: '#1d4ed8', provider };
  }
  if (hay.includes('subnet')) {
    return { svg: SUBNET_SVG, badgeColor: '#0284c7', provider };
  }
  if (hay.includes('region')) {
    return { svg: REGION_SVG, badgeColor: '#475569', provider };
  }
  if (hay.includes('cloud run') || hay.includes('lambda') || hay.includes('fargate')) {
    return { svg: CLOUD_RUN_SVG, badgeColor: '#2563eb', provider };
  }
  if (hay.includes('gke') || hay.includes('eks') || hay.includes('kubernetes') || hay.includes('k8s')) {
    return { svg: KUBERNETES_SVG, badgeColor: '#326ce5', provider };
  }
  if (hay.includes('load balanc') || hay.includes('alb') || hay.includes('ingress') || hay.includes('gateway')) {
    return { svg: LOAD_BALANCER_SVG, badgeColor: '#0f766e', provider };
  }
  if (hay.includes('storage') || hay.includes('sql') || hay.includes('postgres') || hay.includes('rds') || hay.includes('s3') || hay.includes('ssd') || hay.includes('git')) {
    return { svg: DATABASE_SVG, badgeColor: '#0891b2', provider };
  }
  if (hay.includes('pub/sub') || hay.includes('kafka') || hay.includes('sqs') || hay.includes('queue') || hay.includes('event')) {
    return { svg: QUEUE_SVG, badgeColor: '#d97706', provider };
  }
  if (hay.includes('react') || hay.includes('web') || hay.includes('browser') || hay.includes('pwa') || hay.includes('vite')) {
    return { svg: WEB_APP_SVG, badgeColor: '#0284c7', provider: 'Web' };
  }
  if (hay.includes('ngj') || hay.includes('java') || hay.includes('javalin') || hay.includes('structurizr')) {
    return { svg: JVM_SVG, badgeColor: '#334155', provider };
  }

  return { svg: DEFAULT_BOX_SVG, badgeColor: node.stroke || '#1d4ed8', provider };
}
