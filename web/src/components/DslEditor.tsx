import Editor, { type OnMount } from '@monaco-editor/react';

interface DslEditorProps {
  value: string;
  language?: 'structurizr-dsl' | 'markdown';
  onChange: (next: string) => void;
  onSave: () => void;
}

const registerStructurizrLanguage: OnMount = (editor, monaco) => {
  const alreadyRegistered = monaco.languages
    .getLanguages()
    .some((lang: { id: string }) => lang.id === 'structurizr-dsl');

  if (!alreadyRegistered) {
    monaco.languages.register({ id: 'structurizr-dsl' });
    monaco.languages.setMonarchTokensProvider('structurizr-dsl', {
      keywords: [
        'workspace',
        'model',
        'views',
        'styles',
        'element',
        'relationship',
        'person',
        'softwareSystem',
        'container',
        'component',
        'deploymentEnvironment',
        'deploymentNode',
        'infrastructureNode',
        'containerInstance',
        'softwareSystemInstance',
        'systemLandscape',
        'systemContext',
        'deployment',
        'dynamic',
        'filtered',
        'include',
        'exclude',
        'autoLayout',
        'tags',
        'description',
        'technology',
        'properties',
        'theme',
        'themes',
        'shape',
        'background',
        'color',
        'stroke',
        'border',
        'group',
        'enterprise'
      ],
      tokenizer: {
        root: [
          [/![a-zA-Z_][\w-]*/, 'keyword.directive'],
          [/\/\/.*$/, 'comment'],
          [/#.*$/, 'comment'],
          [/\/\*/, 'comment', '@comment'],
          [/"([^"\\]|\\.)*"/, 'string'],
          [/->/, 'operator'],
          [/#[0-9a-fA-F]{6}\b/, 'number.hex'],
          [/[a-zA-Z_][\w-]*/, {
            cases: {
              '@keywords': 'keyword',
              '@default': 'identifier'
            }
          }],
          [/[{}()[\]]/, '@brackets'],
          [/\d+/, 'number']
        ],
        comment: [
          [/[^/*]+/, 'comment'],
          [/\*\//, 'comment', '@pop'],
          [/[/*]/, 'comment']
        ]
      }
    });

    monaco.editor.defineTheme('chaldeas-drafting', {
      base: 'vs',
      inherit: true,
      rules: [
        { token: 'keyword', foreground: '1d4ed8', fontStyle: 'bold' },
        { token: 'keyword.directive', foreground: '9a3412', fontStyle: 'bold' },
        { token: 'string', foreground: '0f766e' },
        { token: 'comment', foreground: '8b949e', fontStyle: 'italic' },
        { token: 'operator', foreground: 'be123c', fontStyle: 'bold' },
        { token: 'identifier', foreground: '171c26' }
      ],
      colors: {
        'editor.background': '#ffffff',
        'editor.lineHighlightBackground': '#f5f4ef',
        'editorLineNumber.foreground': '#9aa3b2',
        'editorCursor.foreground': '#1d4ed8'
      }
    });
  }

  monaco.editor.setTheme('chaldeas-drafting');

  editor.addCommand(monaco.KeyMod.CtrlCmd | monaco.KeyCode.KeyS, () => {
    onSaveRef.current();
  });
};

const onSaveRef: { current: () => void } = { current: () => {} };

export function DslEditor({
  value,
  language = 'structurizr-dsl',
  onChange,
  onSave
}: DslEditorProps) {
  onSaveRef.current = onSave;

  return (
    <Editor
      height="100%"
      language={language}
      theme="chaldeas-drafting"
      value={value}
      onChange={(next) => onChange(next ?? '')}
      onMount={registerStructurizrLanguage}
      options={{
        minimap: { enabled: false },
        fontFamily: "'JetBrains Mono', ui-monospace, monospace",
        fontSize: 13,
        lineHeight: 21,
        tabSize: language === 'markdown' ? 2 : 4,
        wordWrap: language === 'markdown' ? 'on' : 'off',
        scrollBeyondLastLine: false,
        smoothScrolling: true,
        padding: { top: 12, bottom: 16 },
        renderLineHighlight: 'line',
        automaticLayout: true
      }}
    />
  );
}
