import { visit } from 'unist-util-visit';

interface MdastNode {
  type: string;
  value?: string;
  children?: MdastNode[];
  data?: Record<string, unknown>;
}

const DIRECTIVE_LINE_RE = /^::?:c4-view\{([^}]*)\}\s*$/;

function parseDirectiveAttributes(rawAttrs: string): Record<string, string> {
  const attrs: Record<string, string> = {};
  const attrRe = /([a-zA-Z0-9_-]+)\s*=\s*(?:"([^"]*)"|'([^']*)'|([^\s}]+))/g;
  let match: RegExpExecArray | null;
  while ((match = attrRe.exec(rawAttrs)) !== null) {
    const key = match[1];
    const val = match[2] ?? match[3] ?? match[4] ?? '';
    attrs[key] = val;
  }
  return attrs;
}

function paragraphToText(node: MdastNode): string | null {
  if (!node.children || node.children.length === 0) return null;
  const parts: string[] = [];
  for (const child of node.children) {
    if (child.type === 'text' && typeof child.value === 'string') {
      parts.push(child.value);
    } else if (child.type === 'break') {
      parts.push('\n');
    } else {
      return null;
    }
  }
  return parts.join('');
}

function makeEmbedNode(rawAttrs: string): MdastNode {
  const attrs = parseDirectiveAttributes(rawAttrs);
  return {
    type: 'c4ViewEmbed',
    data: {
      hName: 'c4-view-embed',
      hProperties: {
        'data-view-key': attrs.key ?? attrs.view ?? '',
        'data-theme': attrs.theme ?? 'c4',
        'data-height': attrs.height ?? ''
      }
    }
  };
}

export function remarkC4Embed() {
  return (tree: MdastNode) => {
    visit(tree, 'paragraph', (node: MdastNode, index: number | undefined, parent: MdastNode | undefined) => {
      if (!parent || !Array.isArray(parent.children) || typeof index !== 'number') {
        return;
      }

      const text = paragraphToText(node);
      if (text === null || !text.includes('c4-view{')) {
        return;
      }

      const lines = text.split(/\r?\n/);
      const replacement: MdastNode[] = [];
      let textBuffer: string[] = [];
      let insideDirectiveBlock = false;
      let changed = false;

      const flushTextBuffer = () => {
        const joined = textBuffer.join('\n').trim();
        if (joined.length > 0) {
          replacement.push({
            type: 'paragraph',
            children: [{ type: 'text', value: joined }]
          });
        }
        textBuffer = [];
      };

      for (const line of lines) {
        const trimmed = line.trim();
        const match = DIRECTIVE_LINE_RE.exec(trimmed);
        if (match) {
          flushTextBuffer();
          replacement.push(makeEmbedNode(match[1]));
          insideDirectiveBlock = trimmed.startsWith(':::');
          changed = true;
          continue;
        }
        if (insideDirectiveBlock && trimmed === ':::') {
          insideDirectiveBlock = false;
          changed = true;
          continue;
        }
        insideDirectiveBlock = false;
        textBuffer.push(line);
      }

      if (!changed) {
        return;
      }

      flushTextBuffer();
      parent.children.splice(index, 1, ...replacement);
      return index + replacement.length;
    });
  };
}
