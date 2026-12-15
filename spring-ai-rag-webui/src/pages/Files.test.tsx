import { beforeEach, describe, expect, it, vi } from 'vitest';
import userEvent from '@testing-library/user-event';
import { act, fireEvent, render, screen, waitFor, within } from '@testing-library/react';
import { MemoryRouter, useLocation } from 'react-router-dom';
import { Files } from './Files';
import { filesApi } from '../api/files';

const mockUseQuery = vi.fn();
const mockShowToast = vi.fn();

vi.mock('@tanstack/react-query', () => ({
  useQuery: (...args: unknown[]) => mockUseQuery(...args),
  useQueryClient: () => ({
    invalidateQueries: vi.fn().mockResolvedValue(undefined),
  }),
}));

vi.mock('../api/files', () => ({
  filesApi: {
    listTree: vi.fn(),
    importPdf: vi.fn(),
    triggerEmbedding: vi.fn(),
    getRawFile: vi.fn(),
    getPreviewHtml: vi.fn(),
  },
}));

vi.mock('../api/collections', () => ({
  collectionsApi: {
    list: vi.fn(),
  },
}));

vi.mock('../components/Toast', () => ({
  useToast: () => ({ showToast: mockShowToast }),
}));

vi.mock('../components/FilePreview/FilePreview', () => ({
  FilePreview: ({ entry }: { entry: { path: string } }) => (
    <div data-testid="file-preview">{entry.path}</div>
  ),
}));

const LocationProbe = () => {
  const location = useLocation();
  return <output data-testid="location-search">{location.search}</output>;
};

const renderFiles = (
  initialEntry = window.location.pathname + window.location.search,
) => render(
  <MemoryRouter initialEntries={[initialEntry]}>
    <Files />
    <LocationProbe />
  </MemoryRouter>,
);

describe('Files', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>).mockResolvedValue({
      documentId: 1,
      title: 'Sample PDF',
      newlyCreated: true,
      embedStatus: 'COMPLETED',
      embedMessage: null,
      chunksCreated: 3,
      uuid: 'sample-pdf',
      entryMarkdown: 'sample-pdf/document.md',
    });
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return {
          data: {
            data: {
              collections: [
                {
                  id: 10,
                  collectionKey: 'customer:manual',
                  name: 'Knowledge Base',
                  documentCount: 0,
                },
              ],
            },
          },
        };
      }
      const path = String(options.queryKey[1] ?? '');
      return {
        data: {
          data: {
            path,
            entries: path
              ? path === 'sample-pdf/'
                ? [
                    {
                      name: 'default.md',
                      path: 'sample-pdf/default.md',
                      type: 'file',
                      mimeType: 'text/markdown',
                      size: 100,
                      createdAt: '2026-08-15T09:00:00Z',
                    },
                  ]
                : []
              : [
                  {
                    name: 'older-pdf',
                    path: 'older-pdf/',
                    type: 'directory',
                    mimeType: null,
                    size: 0,
                    createdAt: '2026-08-14T09:00:00Z',
                  },
                    {
                      name: 'sample-pdf',
                      path: 'sample-pdf/',
                      type: 'directory',
                      mimeType: null,
                      size: 0,
                      createdAt: '2026-08-15T09:00:00Z',
                      displayName: 'Readable manual.pdf',
                      originalFilename: 'Readable manual.pdf',
                      importId: 'sample-pdf',
                      sourceType: 'PDF',
                    },
                  {
                    name: 'newest-pdf',
                    path: 'newest-pdf/',
                    type: 'directory',
                    mimeType: null,
                    size: 0,
                    createdAt: '2026-08-16T09:00:00Z',
                  },
                ],
            total: path ? 0 : 3,
          },
        },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  it('passes the selected collection key when embedding an imported PDF', async () => {
    renderFiles();

    fireEvent.click(screen.getByText('sample-pdf'));
    fireEvent.change(screen.getByTestId('files-rag-collection-select'), {
      target: { value: 'customer:manual' },
    });
    fireEvent.click(screen.getByRole('button', { name: 'files.addToRag' }));

    await waitFor(() => {
      expect(filesApi.triggerEmbedding).toHaveBeenCalledWith(
        'sample-pdf',
        undefined,
        false,
        'customer:manual',
      );
    });
  });

  it('sorts imports newest first by default and toggles to oldest first', () => {
    renderFiles();

    const paths = () => screen.getAllByTestId('file-tree-entry')
      .map(entry => entry.getAttribute('data-entry-path'));

    expect(paths()).toEqual(['newest-pdf/', 'sample-pdf/', 'older-pdf/']);

    fireEvent.click(screen.getByTestId('files-import-time-sort'));

    expect(paths()).toEqual(['older-pdf/', 'sample-pdf/', 'newest-pdf/']);
  });

  it('states the sort direction as data, not as an arrow glyph', () => {
    // The direction used to be conveyed only by a `↓`/`↑` character, which no
    // test could assert without pinning a Unicode code point. It is now an
    // explicit attribute, so the affordance and the order are testable apart.
    renderFiles();

    const sort = () => screen.getByTestId('files-import-time-sort');
    expect(sort()).toHaveAttribute('data-sort-direction', 'desc');

    fireEvent.click(sort());

    expect(sort()).toHaveAttribute('data-sort-direction', 'asc');
  });

  it('restores ascending import-time sorting from a direct URL', () => {
    renderFiles('/webui/files?sort=asc');

    const paths = screen.getAllByTestId('file-tree-entry')
      .map(entry => entry.getAttribute('data-entry-path'));

    expect(paths).toEqual(['older-pdf/', 'sample-pdf/', 'newest-pdf/']);
  });

  it('orders timestamp-less entries last and breaks time ties by name', () => {
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      const entry = (name: string, createdAt: string | null) => ({
        name,
        path: `${name}/`,
        type: 'directory',
        mimeType: null,
        size: 0,
        createdAt,
      });
      return {
        data: { data: { path, entries: path ? [] : [
          entry('no-time', null),
          entry('zeta', '2026-08-15T09:00:00Z'),
          entry('beta', '2026-08-15T09:00:00Z'),
          entry('newer', '2026-08-16T09:00:00Z'),
          entry('older', '2026-08-14T09:00:00Z'),
          entry('bad-time', 'not-a-date'),
        ], total: 6 } },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });

    renderFiles();
    const paths = () => screen.getAllByTestId('file-tree-entry')
      .map(entry => entry.getAttribute('data-entry-path'));

    // desc：有时间者新→旧，同时间按名称升序决胜；无有效时间者垫底。
    expect(paths()).toEqual([
      'newer/', 'beta/', 'zeta/', 'older/',
      'bad-time/', 'no-time/',
    ]);
  });

  it('normalizes a bare slash deep link to the root directory', () => {
    renderFiles('/webui/files?path=%2F');

    // path='/' 规范化为根目录：正常列出根级条目而非报错。
    const paths = screen.getAllByTestId('file-tree-entry')
      .map(entry => entry.getAttribute('data-entry-path'));
    expect(paths).toEqual(['newest-pdf/', 'sample-pdf/', 'older-pdf/']);
  });

  it('opens a safe file deep link and previews the indexed file', async () => {
    window.history.replaceState(
      {},
      '',
      '/webui/files?path=sample-pdf%2F&file=sample-pdf%2Fdefault.md',
    );

    renderFiles();

    expect(await screen.findByTestId('file-preview'))
      .toHaveTextContent('sample-pdf/default.md');
    expect(screen.getByTitle('sample-pdf/')).toBeInTheDocument();
  });

  it('updates the preview when the file changes within the same directory', async () => {
    window.history.replaceState(
      {},
      '',
      '/webui/files?path=sample-pdf%2F',
    );

    renderFiles();

    await screen.findByTitle('default.md');
    fireEvent.click(screen.getByTitle('default.md'));

    expect(await screen.findByTestId('file-preview'))
      .toHaveTextContent('sample-pdf/default.md');
  });

  it('rejects unsafe deep links and falls back to the root directory', () => {
    window.history.replaceState(
      {},
      '',
      '/webui/files?path=..%2Fsecret%2F&file=..%2Fsecret%2Fdefault.md',
    );

    renderFiles();

    expect(screen.getByTitle('files.root')).toBeInTheDocument();
    expect(screen.queryByTestId('file-preview')).not.toBeInTheDocument();
  });

  it('shows a readable imported name, keeps the UUID visible, and filters both', () => {
    renderFiles('/webui/files?q=readable');

    expect(within(screen.getByTestId('files-tree-panel')).getByText('Readable manual.pdf')).toBeVisible();
    expect(screen.getByText('sample-pdf')).toBeVisible();
    expect(screen.getAllByTestId('file-tree-entry')).toHaveLength(1);
  });

  it('restores the selected RAG collection after the page is remounted', () => {
    const first = renderFiles('/webui/files?path=sample-pdf%2F');
    fireEvent.change(screen.getByTestId('files-rag-collection-select'), {
      target: { value: 'customer:manual' },
    });
    first.unmount();

    renderFiles('/webui/files?path=sample-pdf%2F');
    expect(screen.getByTestId('files-rag-collection-select'))
      .toHaveValue('customer:manual');
  });

  it('keeps the command bar mounted while directory context changes', () => {
    renderFiles();

    const commandBar = screen.getByTestId('files-command-bar');
    expect(screen.queryByTestId('files-rag-actions')).not.toBeInTheDocument();

    fireEvent.click(screen.getByText('sample-pdf'));

    expect(screen.getByTestId('files-command-bar')).toBe(commandBar);
    expect(screen.getByTestId('location-search')).toHaveTextContent(/^$/);
    expect(screen.getByTestId('files-rag-actions')).toBeVisible();
    expect(screen.getByTestId('files-rag-collection-select')).toBeEnabled();
    expect(screen.getByRole('button', { name: 'files.addToRag' })).toBeEnabled();
  });

  it('selects a folder on click and opens it on double-click or Enter', () => {
    renderFiles();

    const folder = within(screen.getByTestId('files-tree-panel')).getByTitle('Readable manual.pdf');
    fireEvent.click(folder);
    expect(screen.getByTestId('location-search')).toHaveTextContent(/^$/);
    expect(screen.getByText('files.openFolder')).toBeVisible();

    fireEvent.keyDown(folder, { key: 'Enter' });
    expect(screen.getByTestId('location-search')).toHaveTextContent(
      '?path=sample-pdf%2F',
    );
  });

  it('keeps the parent entry available when a folder is empty or filtered out', () => {
    renderFiles('/webui/files?path=sample-pdf%2F&q=missing');

    expect(screen.getByTestId('files-parent-entry')).toBeVisible();
    expect(screen.getByText('files.noMatches')).toBeVisible();
  });

  it('shows the empty-directory state when a restricted key sees no files', () => {
    // 受限 API key 下 V70 历史文件因无归属而被过滤，接口返回 200 + 空 entries；
    // 页面必须显示空态而不是报错。
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      return { data: { data: { path: '', entries: [] } } };
    });

    renderFiles();

    expect(screen.getByText('files.empty')).toBeVisible();
    expect(screen.queryByTestId('files-error')).toBeNull();
  });

  it('commits one navigation for a burst of typing, not one per character', () => {
    // Batch 939. `onChange` used to call `commitQuery` directly, so six letters meant six
    // `navigateTo` calls: six history replacements and six `rememberRoute` writes, each a
    // synchronous `sessionStorage` read-merge-write on the main thread — and six
    // react-query keys, because the query is part of the one above.
    //
    // Fake timers, and a real gap between the keys, are load-bearing here. The first
    // draft fired all six `change` events in one synchronous loop, which React batches
    // into a single render: the debounce delay could be set to zero and the test still
    // passed, because one render means one commit either way. A probe that stays green
    // under the mutation it exists to catch is a test that measures nothing.
    vi.useFakeTimers();
    const setItem = vi.spyOn(Storage.prototype, 'setItem');
    // Scoped to the route-memory key: mounting already writes the panel width and the
    // selected collection, and counting those would make the assertion meaningless.
    const ROUTES_KEY = 'spring-ai-rag:webui:v1:routes';
    const routeWrites = () => setItem.mock.calls.filter(([key]) => key === ROUTES_KEY);

    try {
      renderFiles();
      const input = screen.getByLabelText('files.searchLabel');

      for (const value of ['s', 'sp', 'spr', 'spri', 'sprin', 'spring']) {
        fireEvent.change(input, { target: { value } });
        // 50 ms between keys: longer than nothing, shorter than the 250 ms pause.
        act(() => { vi.advanceTimersByTime(50); });
      }

      // 300 ms of typing, but never 250 ms of silence, so nothing has been committed.
      expect(screen.getByTestId('location-search')).toHaveTextContent(/^$/);
      expect(routeWrites()).toHaveLength(0);

      act(() => { vi.advanceTimersByTime(250); });

      expect(screen.getByTestId('location-search')).toHaveTextContent('?q=spring');
      expect(routeWrites()).toHaveLength(1);
    } finally {
      setItem.mockRestore();
      vi.useRealTimers();
    }
  });

  it('applies the query on blur without waiting out the debounce', () => {
    // The reason the debounce exposes a flush: type and immediately click a row, and the
    // list on screen has to be the list for the box above it. Asserted with the clock
    // stopped — waiting 250 ms of real time would let the debounce satisfy the
    // expectation on its own, which is the other way this test could pass for free.
    vi.useFakeTimers();
    try {
      renderFiles();
      const input = screen.getByLabelText('files.searchLabel');

      fireEvent.change(input, { target: { value: 'sample' } });
      fireEvent.blur(input);

      expect(screen.getByTestId('location-search')).toHaveTextContent('?q=sample');
    } finally {
      vi.useRealTimers();
    }
  });

  it('does not navigate during Chinese IME composition and commits after it ends', async () => {
    renderFiles();
    const input = screen.getByLabelText('files.searchLabel');

    fireEvent.compositionStart(input);
    fireEvent.change(input, { target: { value: '中文' } });
    await new Promise(resolve => window.setTimeout(resolve, 300));

    expect(input).toHaveValue('中文');
    expect(screen.getByTestId('location-search')).toHaveTextContent(/^$/);

    fireEvent.compositionEnd(input, { data: '中文' });

    await waitFor(() => {
      expect(screen.getByTestId('location-search'))
        .toHaveTextContent('?q=%E4%B8%AD%E6%96%87');
    });
  });

  it('resizes the directory panel with the keyboard and remembers the width', async () => {
    renderFiles();
    const splitter = screen.getByRole('separator', {
      name: 'files.resizeDirectoryList',
    });

    expect(splitter).toHaveAttribute('aria-valuenow', '320');
    fireEvent.keyDown(splitter, { key: 'ArrowRight' });
    expect(splitter).toHaveAttribute('aria-valuenow', '336');

    await waitFor(() => {
      expect(window.sessionStorage.getItem('spring-ai-rag:webui:v1:files-layout'))
        .toBe(JSON.stringify({ treePanelWidth: 336 }));
    });
  });
});

// ─── Embedding outcomes, raw opening, upload and pointer resize (Batch 78) ──

describe('Files embedding outcomes and raw opening', () => {
  // 进入导入目录但未选中文件，命令栏的 Add to RAG 面板才会渲染。
  const deepLinkIntoPdf = () => {
    window.history.replaceState(
      {},
      '',
      '/webui/files?path=sample-pdf%2F',
    );
  };

  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      return {
        data: {
          data: {
            path,
            entries: path === 'sample-pdf/'
              ? [{
                  name: 'default.md',
                  path: 'sample-pdf/default.md',
                  type: 'file',
                  mimeType: 'text/markdown',
                  size: 100,
                  createdAt: '2026-08-15T09:00:00Z',
                }]
              : [],
            total: 1,
          },
        },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  async function openAddToRag() {
    deepLinkIntoPdf();
    renderFiles();
    const button = await screen.findByRole('button', { name: 'files.addToRag' });
    await userEvent.setup().click(button);
    return button;
  }

  it('reports a cached embedding as an info toast', async () => {
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>).mockResolvedValue({
      embedStatus: 'CACHED',
      embedMessage: 'already indexed',
      chunksCreated: 0,
    });

    await openAddToRag();

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith('files.embedCached', 'info');
    });
  });

  it('reports a failed embedding with its message', async () => {
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>).mockResolvedValue({
      embedStatus: 'FAILED',
      embedMessage: 'provider down',
      chunksCreated: null,
    });

    await openAddToRag();

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith(
        'files.embedFailedGeneric provider down',
        'error',
      );
    });
    expect(screen.getByText('files.embedFailedGeneric provider down')).toBeInTheDocument();
  });

  it('reports an embedding request failure through the alert role', async () => {
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>)
      .mockRejectedValue(new Error('network gone'));

    await openAddToRag();

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith(
        'files.embedError (network gone)',
        'error',
      );
    });
    expect(screen.getByRole('alert')).toHaveTextContent('network gone');
  });

  it('opens the raw file as a blob and surfaces failures as a toast', async () => {
    const objectUrl = 'blob:mock-url';
    const createObjectURL = vi.fn().mockReturnValue(objectUrl);
    URL.createObjectURL = createObjectURL as unknown as typeof URL.createObjectURL;
    const openSpy = vi.spyOn(window, 'open').mockReturnValue(null);
    const user = userEvent.setup();

    // 进入目录后点击文件打开预览面板。
    window.history.replaceState({}, '', '/webui/files?path=sample-pdf%2F');
    renderFiles();
    fireEvent.click(await screen.findByTitle('default.md'));
    await screen.findByTestId('file-preview');
    (filesApi.getRawFile as ReturnType<typeof vi.fn>).mockResolvedValue(
      new Blob(['raw']),
    );

    await user.click(screen.getByRole('button', { name: 'files.openRaw' }));

    await waitFor(() => {
      expect(createObjectURL).toHaveBeenCalled();
      expect(openSpy).toHaveBeenCalledWith(
        objectUrl, '_blank', 'noopener,noreferrer',
      );
    });

    (filesApi.getRawFile as ReturnType<typeof vi.fn>)
      .mockRejectedValue(new Error('binary missing'));
    await user.click(screen.getByRole('button', { name: 'files.openRaw' }));

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith(
        'files.previewError (binary missing)',
        'error',
      );
    });
    openSpy.mockRestore();
  });
});

describe('Files upload and pointer resize', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      return {
        data: {
          data: { path, entries: [], total: 0 },
        },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  it('rejects non-pdf uploads before calling the import api', async () => {
    renderFiles();
    await screen.findByText('files.title');

    // userEvent.upload 会遵守 accept=".pdf" 而跳过 .txt，这里直接派发 change。
    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    Object.defineProperty(input, 'files', {
      value: [new File(['x'], 'notes.txt')],
    });
    fireEvent.change(input);

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith('files.onlyPdf', 'error');
    });
    expect(filesApi.importPdf).not.toHaveBeenCalled();
  });

  it('imports a pdf and navigates into its new directory', async () => {
    (filesApi.importPdf as ReturnType<typeof vi.fn>).mockResolvedValue({
      uuid: 'fresh-import',
      filesStored: 4,
    });

    renderFiles();
    await screen.findByText('files.title');

    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.setup().upload(input, new File(['pdf'], 'doc.pdf'));

    await waitFor(() => {
      expect(filesApi.importPdf).toHaveBeenCalledWith(expect.any(File));
    });
    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith(
        'files.importSuccess',
        'success',
      );
      expect(screen.getByTestId('location-search')).toHaveTextContent(
        'path=fresh-import%2F',
      );
    });
  });

  it('resizes the directory panel by pointer drag and stops on release', async () => {
    if (!HTMLElement.prototype.setPointerCapture) {
      HTMLElement.prototype.setPointerCapture = vi.fn();
      HTMLElement.prototype.releasePointerCapture = vi.fn();
      HTMLElement.prototype.hasPointerCapture = vi.fn().mockReturnValue(true);
    }

    renderFiles();
    await screen.findByText('files.title');

    const splitter = screen.getByRole('separator', {
      name: 'files.resizeDirectoryList',
    });
    expect(splitter).toHaveAttribute('aria-valuenow', '320');

    fireEvent.pointerDown(splitter, { button: 0, pointerId: 7, clientX: 300 });
    fireEvent.pointerMove(splitter, { pointerId: 7, clientX: 380 });
    expect(splitter).toHaveAttribute('aria-valuenow', '400');

    // 另一个 pointerId 的移动不生效。
    fireEvent.pointerMove(splitter, { pointerId: 9, clientX: 500 });
    expect(splitter).toHaveAttribute('aria-valuenow', '400');

    fireEvent.pointerUp(splitter, { pointerId: 7 });
    fireEvent.pointerMove(splitter, { pointerId: 7, clientX: 520 });
    expect(splitter).toHaveAttribute('aria-valuenow', '400');

    // Home 键回到最小宽度。
    fireEvent.keyDown(splitter, { key: 'Home' });
    expect(splitter).toHaveAttribute('aria-valuenow', '240');
  });
});

describe('Files tree rendering: icons, sizes and unsafe paths', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>).mockResolvedValue({});
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      return {
        data: {
          data: {
            path,
            entries: path
              ? []
              : [
                  {
                    name: 'doc.pdf',
                    path: 'doc.pdf',
                    type: 'file',
                    mimeType: 'application/pdf',
                    size: 512,
                    createdAt: '2026-08-16T09:00:00Z',
                  },
                  {
                    name: 'photo.png',
                    path: 'photo.png',
                    type: 'file',
                    mimeType: 'image/png',
                    size: 2048,
                    createdAt: '2026-08-16T09:00:00Z',
                  },
                  {
                    name: 'data.json',
                    path: 'data.json',
                    type: 'file',
                    mimeType: 'application/json',
                    size: 3145728,
                    createdAt: '2026-08-16T09:00:00Z',
                  },
                  {
                    name: 'archive.bin',
                    path: 'archive.bin',
                    type: 'file',
                    mimeType: 'application/octet-stream',
                    size: 100,
                    createdAt: '2026-08-16T09:00:00Z',
                  },
                ],
            total: path ? 0 : 4,
          },
        },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  const withImportIdentityEntry = () => {
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      return {
        data: {
          data: {
            path,
            entries: path
              ? []
              : [
                  {
                    name: 'sample-pdf',
                    path: 'sample-pdf/',
                    type: 'directory',
                    mimeType: null,
                    size: 0,
                    createdAt: '2026-08-15T09:00:00Z',
                    displayName: 'Readable manual.pdf',
                    originalFilename: 'Readable manual.pdf',
                    importId: 'sample-pdf',
                    sourceType: 'PDF',
                  },
                ],
            total: path ? 0 : 1,
          },
        },
      };
    });
  };

  it('surfaces a failed pdf import with an error toast and inline error', async () => {
    (filesApi.importPdf as ReturnType<typeof vi.fn>)
      .mockRejectedValueOnce(new Error('boom'));
    renderFiles();
    await screen.findByText('files.title');

    const input = document.querySelector('input[type="file"]') as HTMLInputElement;
    await userEvent.setup().upload(input, new File(['pdf'], 'doc.pdf'));

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith('files.importError (boom)', 'error');
    });
    expect(screen.getByText('files.importError (boom)')).toBeInTheDocument();
  });

  it('imports a pdf dropped onto the upload area', async () => {
    (filesApi.importPdf as ReturnType<typeof vi.fn>).mockResolvedValue({
      uuid: 'dropped-import',
      filesStored: 1,
    });
    renderFiles();
    await screen.findByText('files.title');

    const area = screen.getByTitle('files.uploadTitle');
    const file = new File(['pdf'], 'dropped.pdf');
    fireEvent.drop(area, { dataTransfer: { files: [file] } });

    await waitFor(() => {
      expect(filesApi.importPdf).toHaveBeenCalledWith(file);
    });
  });

  it('copies an import id to the clipboard with a success toast', async () => {
    const user = userEvent.setup();
    const writeText = vi.fn().mockResolvedValue(undefined);
    // userEvent.setup 会接管 clipboard，桩必须在 setup 之后打。
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true,
    });
    withImportIdentityEntry();
    renderFiles();
    await screen.findByText('files.title');

    await user.click(
      screen.getByRole('button', { name: 'files.copyImportId' }),
    );

    await waitFor(() => expect(writeText).toHaveBeenCalledWith('sample-pdf'));
    expect(mockShowToast).toHaveBeenCalledWith('files.importIdCopied', 'success');
  });

  it('reports a toast when copying the import id fails', async () => {
    const user = userEvent.setup();
    const writeText = vi.fn().mockRejectedValue(new Error('denied'));
    Object.defineProperty(navigator, 'clipboard', {
      value: { writeText },
      configurable: true,
    });
    withImportIdentityEntry();
    renderFiles();
    await screen.findByText('files.title');

    await user.click(
      screen.getByRole('button', { name: 'files.copyImportId' }),
    );

    await waitFor(() => {
      expect(mockShowToast).toHaveBeenCalledWith('files.importIdCopyFailed', 'error');
    });
  });

  it('navigates to the parent directory via the go-up control', async () => {
    renderFiles('/webui/files?path=a%2Fb%2F');
    await screen.findByText('files.title');

    const [goUpButton] = screen.getAllByRole('button', { name: 'files.goUp' });
    await userEvent.setup().click(goUpButton);

    expect(screen.getByTestId('location-search')).toHaveTextContent('path=a%2F');
  });

  it('renders the tree error box when the tree query fails', () => {
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return {
          data: {
            data: {
              collections: [],
            },
          },
        };
      }
      if (options.queryKey[0] === 'files-tree') {
        return {
          data: undefined,
          error: new Error('tree down'),
          isLoading: false,
        };
      }
      return { data: undefined };
    });

    renderFiles();
    expect(screen.getByText('Error: tree down')).toBeInTheDocument();
  });

  it('renders mime-specific icons and human readable sizes', () => {
    const { container } = renderFiles();

    expect(screen.getByText('doc.pdf')).toBeInTheDocument();
    // FileIcon 的映射按语义断言，而不是匹配某个 Unicode 字符：
    // 断言的是"pdf 条目拿到 pdf 图标"，而不是"页面上出现某个字形"。

    const kinds = [...container.querySelectorAll('[data-file-icon]')].map(node =>
      node.getAttribute('data-file-icon'),
    );
    expect(kinds).toContain('pdf');
    expect(kinds).toContain('image');
    expect(kinds).toContain('text');
    expect(kinds).toContain('file');
    // 图标是装饰性的：语义由旁边的条目名承担。
    for (const icon of container.querySelectorAll('[data-file-icon] svg')) {
      expect(icon).toHaveAttribute('aria-hidden', 'true');
    }
    // formatSize：<1KB B、<1MB KB、≥1MB MB。
    expect(screen.getByText('512 B')).toBeInTheDocument();
    expect(screen.getByText('2.0 KB')).toBeInTheDocument();
    expect(screen.getByText('3.0 MB')).toBeInTheDocument();
  });

  it('rejects deep links with backslashes or control characters', () => {
    window.history.replaceState(
      {},
      '',
      '/webui/files?path=bad%5Cpath',
    );
    const { unmount } = renderFiles();
    expect(screen.getByTitle('files.root')).toBeInTheDocument();
    unmount();

    window.history.replaceState(
      {},
      '',
      '/webui/files?path=bad%01dir',
    );
    renderFiles();
    expect(screen.getByTitle('files.root')).toBeInTheDocument();
  });

  it('strips leading slashes from deep-linked directories', () => {
    window.history.replaceState(
      {},
      '',
      '/webui/files?path=%2Fsample-pdf%2F',
    );

    renderFiles();

    // 归一化后进入 sample-pdf/ 目录：面包屑出现该层级（根目录下没有）。
    expect(
      screen.getAllByText('sample-pdf').length,
    ).toBeGreaterThanOrEqual(1);
  });
});

describe('Files resizer guards, keyboard extremes and selection', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>).mockResolvedValue({});
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      return {
        data: {
          data: {
            path,
            entries: path
              ? []
              : [{
                  name: 'folder',
                  path: 'folder/',
                  type: 'directory',
                  mimeType: null,
                  size: 0,
                  createdAt: '2026-08-16T09:00:00Z',
                }],
            total: path ? 0 : 1,
          },
        },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  it('ignores non-left-button drags and mismatched pointer ids', () => {
    renderFiles();
    const splitter = screen.getByRole('separator', {
      name: 'files.resizeDirectoryList',
    });

    // 右键不启动拖拽。
    fireEvent.pointerDown(splitter, { button: 2, pointerId: 7, clientX: 0 });
    expect(splitter).toHaveAttribute('aria-valuenow', '320');

    // 不同 pointerId 的移动事件被忽略。
    fireEvent.pointerDown(splitter, { button: 0, pointerId: 1, clientX: 0 });
    fireEvent.pointerMove(splitter, { pointerId: 99, clientX: 200 });
    expect(splitter).toHaveAttribute('aria-valuenow', '320');
  });

  it('supports Home and End keyboard extremes for the tree panel', () => {
    renderFiles();
    const splitter = screen.getByRole('separator', {
      name: 'files.resizeDirectoryList',
    });
    expect(splitter).toHaveAttribute('aria-valuenow', '320');

    fireEvent.keyDown(splitter, { key: 'Home' });
    const min = Number(splitter.getAttribute('aria-valuenow'));
    expect(min).toBeLessThan(320);

    fireEvent.keyDown(splitter, { key: 'End' });
    const max = Number(splitter.getAttribute('aria-valuenow'));
    expect(max).toBeGreaterThan(min);
  });

  it('opens the selected entry with Enter or Space and supports double-click', async () => {
    renderFiles();
    const entry = await within(screen.getByTestId('files-tree-panel')).findByText('folder');
    const row = entry.closest('[class*="treeEntry"]') ?? entry.closest('div');

    // 双击打开目录。
    fireEvent.doubleClick(entry);
    await waitFor(() => {
      expect(
        document.querySelector('[class*="breadcrumbItem"]'),
      ).not.toBeNull();
    });

    // 键盘 Enter 同样能打开选中的目录。
    fireEvent.keyDown(row!, { key: 'Enter' });
    expect(
      document.querySelector('[class*="breadcrumbItem"]'),
    ).not.toBeNull();
  });
});

describe('Files upload area, breadcrumbs and nested navigation', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    (filesApi.triggerEmbedding as ReturnType<typeof vi.fn>).mockResolvedValue({});
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      const path = String(options.queryKey[1] ?? '');
      const entries = path === 'folder/'
        ? [{
            name: 'inner',
            path: 'folder/inner/',
            type: 'directory',
            mimeType: null,
            size: 0,
            createdAt: '2026-08-17T09:00:00Z',
          }]
        : [{
            name: 'folder',
            path: 'folder/',
            type: 'directory',
            mimeType: null,
            size: 0,
            createdAt: '2026-08-16T09:00:00Z',
          }];
      return {
        data: { data: { path, entries, total: entries.length } },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  it('toggles the drag-over state on the upload area via drag events', () => {
    renderFiles();
    // 上传区的可访问名来自内容，title 属性仅作提示，按属性直接定位。
    const uploadArea = document.querySelector(
      '[title="files.uploadTitle"]',
    ) as HTMLElement;

    // dragOver 置位高亮，dragLeave 复位。
    fireEvent.dragOver(uploadArea);
    expect(uploadArea.className).toContain('dragOver');
    fireEvent.dragLeave(uploadArea);
    expect(uploadArea.className).not.toContain('dragOver');
  });

  it('opens the file picker from keyboard activation of the upload area', () => {
    renderFiles();
    const uploadArea = document.querySelector(
      '[title="files.uploadTitle"]',
    ) as HTMLElement;

    // 隐藏的 file input 点击在 jsdom 下为 no-op，但不得抛错。
    expect(() => {
      fireEvent.keyDown(uploadArea, { key: 'Enter' });
      fireEvent.keyDown(uploadArea, { key: ' ' });
    }).not.toThrow();
  });

  it('navigates nested directories via the breadcrumb trail', async () => {
    const user = userEvent.setup();
    renderFiles();
    const folderEntry = await within(screen.getByTestId('files-tree-panel')).findByText('folder');
    fireEvent.doubleClick(folderEntry);

    // 进入 folder/ 后面包屑出现 inner 层级。
    const innerCrumb = await screen.findByText('inner');
    await user.click(innerCrumb.closest('button')!);

    // 点击根层级面包屑回到根目录。
    await user.click(screen.getByTitle('files.root'));
    expect(await within(screen.getByTestId('files-tree-panel')).findByText('folder')).toBeInTheDocument();
  });

  it('ignores an empty file selection on the pdf input', () => {
    renderFiles();
    const inputs = document.querySelectorAll('input[type="file"]');
    const pdfInput = Array.from(inputs).find(
      input => input.accept === '.pdf',
    ) as HTMLInputElement;

    expect(() => fireEvent.change(pdfInput, { target: { files: [] } }))
      .not.toThrow();
  });
});

describe('Files locations panel resize', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    window.sessionStorage.clear();
    window.history.replaceState({}, '', '/webui/files');
    mockUseQuery.mockImplementation((options: { queryKey: unknown[] }) => {
      if (options.queryKey[0] === 'files-collections') {
        return { data: { data: { collections: [] } } };
      }
      return {
        data: { data: { path: '', entries: [], total: 0 } },
        isPending: false,
        error: null,
        refetch: vi.fn(),
      };
    });
  });

  const getSplitter = () => screen.getByRole('separator', {
    name: 'files.resizeLocations',
  });

  it('resizes the locations panel with the keyboard and remembers the width', async () => {
    renderFiles();
    const splitter = getSplitter();

    expect(splitter).toHaveAttribute('aria-valuenow', '208');
    fireEvent.keyDown(splitter, { key: 'ArrowRight' });
    expect(splitter).toHaveAttribute('aria-valuenow', '224');

    await waitFor(() => {
      expect(window.sessionStorage.getItem('spring-ai-rag:webui:v1:files-location'))
        .toBe(JSON.stringify({ locationRailWidth: 224 }));
    });
  });

  it('resizes the locations panel by pointer drag and stops on release', () => {
    renderFiles();
    const splitter = getSplitter();

    fireEvent.pointerDown(splitter, { button: 0, pointerId: 7, clientX: 300 });
    fireEvent.pointerMove(splitter, { pointerId: 7, clientX: 380 });
    expect(splitter).toHaveAttribute('aria-valuenow', '288');

    // 不同 pointerId 的移动必须被忽略。
    fireEvent.pointerMove(splitter, { pointerId: 9, clientX: 500 });
    expect(splitter).toHaveAttribute('aria-valuenow', '288');

    fireEvent.pointerUp(splitter, { pointerId: 7 });
    fireEvent.pointerMove(splitter, { pointerId: 7, clientX: 520 });
    expect(splitter).toHaveAttribute('aria-valuenow', '288');
  });

  it('ignores non-left-button drags and clamps keyboard extremes', () => {
    renderFiles();
    const splitter = getSplitter();

    fireEvent.pointerDown(splitter, { button: 2, pointerId: 7, clientX: 0 });
    expect(splitter).toHaveAttribute('aria-valuenow', '208');

    fireEvent.keyDown(splitter, { key: 'Home' });
    expect(splitter).toHaveAttribute('aria-valuenow', '160');
    fireEvent.keyDown(splitter, { key: 'End' });
    expect(splitter).toHaveAttribute('aria-valuenow', '360');
  });

  it('restores a persisted locations panel width', () => {
    window.sessionStorage.setItem(
      'spring-ai-rag:webui:v1:files-location',
      JSON.stringify({ locationRailWidth: 300 }),
    );
    renderFiles();

    expect(getSplitter()).toHaveAttribute('aria-valuenow', '300');
  });
});
