import { QueryClient, QueryClientProvider } from '@tanstack/react-query';
import { render, screen, waitFor } from '@testing-library/react';
import userEvent from '@testing-library/user-event';
import { MemoryRouter, Route, Routes } from 'react-router-dom';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { ToastProvider } from '../components/Toast';
import { DigitalTwins } from './DigitalTwins';

const mockListProfiles = vi.fn();
const mockGetProfile = vi.fn();
const mockCreateProfile = vi.fn();
const mockDeleteProfile = vi.fn();
const mockListWidgets = vi.fn();

vi.mock('../api/digitalTwins', () => ({
  digitalTwinsApi: {
    listProfiles: (...args: unknown[]) => mockListProfiles(...args),
    getProfile: (...args: unknown[]) => mockGetProfile(...args),
    createProfile: (...args: unknown[]) => mockCreateProfile(...args),
    deleteProfile: (...args: unknown[]) => mockDeleteProfile(...args),
    listWidgets: (...args: unknown[]) => mockListWidgets(...args),
    pinDocument: vi.fn(),
    unpinDocument: vi.fn(),
    uploadImportJob: vi.fn(),
    getImportJob: vi.fn(),
    createWidget: vi.fn(),
    deleteWidget: vi.fn(),
  },
}));

vi.mock('../api/collections', () => ({
  collectionsApi: {
    create: vi.fn().mockResolvedValue({ data: { collectionKey: 'ludi-kb' } }),
  },
}));

vi.mock('react-i18next', () => ({
  useTranslation: () => ({
    t: (key: string) => key,
    i18n: { language: 'en' },
  }),
}));

function renderPage(initialPath = '/digital-twins') {
  const qc = new QueryClient({
    defaultOptions: { queries: { retry: false }, mutations: { retry: false } },
  });
  return render(
    <QueryClientProvider client={qc}>
      <ToastProvider>
        <MemoryRouter initialEntries={[initialPath]}>
          <Routes>
            <Route path="/digital-twins" element={<DigitalTwins />} />
            <Route path="/digital-twins/:profileKey" element={<DigitalTwins />} />
          </Routes>
        </MemoryRouter>
      </ToastProvider>
    </QueryClientProvider>,
  );
}

describe('DigitalTwins page', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mockListWidgets.mockResolvedValue({ data: [] });
  });

  it('renders empty state and opens 3-step creation wizard', async () => {
    mockListProfiles.mockResolvedValue({ data: [] });
    mockCreateProfile.mockResolvedValue({
      data: {
        id: 1,
        profileKey: 'alex-twin',
        displayName: 'Alex Twin',
        systemPrompt: 'prompt',
        defaultCollectionKeys: ['alex-twin-kb'],
        defaultChatMode: 'KNOWLEDGE',
        attributionGuardEnabled: true,
        exposeAsOpenAiModel: true,
        enabled: true,
      },
    });
    mockGetProfile.mockResolvedValue({
      data: {
        id: 1,
        profileKey: 'alex-twin',
        displayName: 'Alex Twin',
        systemPrompt: 'prompt',
        defaultCollectionKeys: ['alex-twin-kb'],
        defaultChatMode: 'KNOWLEDGE',
        attributionGuardEnabled: true,
        exposeAsOpenAiModel: true,
        enabled: true,
      },
    });

    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByText('digitalTwins.empty')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'digitalTwins.createFirst' }));
    expect(await screen.findByRole('dialog')).toBeInTheDocument();

    await user.type(screen.getByLabelText('digitalTwins.displayName'), 'Alex Twin');
    await user.click(screen.getByRole('button', { name: 'digitalTwins.wizardSubmit' }));

    await waitFor(() => expect(mockCreateProfile).toHaveBeenCalledTimes(1));
  });

  it('renders profile list and navigates to 4-tab studio workbench', async () => {
    mockListProfiles.mockResolvedValue({
      data: [
        {
          id: 2,
          profileKey: 'twin-ludi',
          displayName: 'Ludi Twin',
          description: 'Architecture advisor',
          systemPrompt: 'prompt',
          defaultCollectionKeys: ['ludi-kb'],
          defaultChatMode: 'KNOWLEDGE',
          attributionGuardEnabled: true,
          exposeAsOpenAiModel: true,
          enabled: true,
        },
      ],
    });
    mockGetProfile.mockResolvedValue({
      data: {
        id: 2,
        profileKey: 'twin-ludi',
        displayName: 'Ludi Twin',
        description: 'Architecture advisor',
        systemPrompt: 'prompt',
        defaultCollectionKeys: ['ludi-kb'],
        defaultChatMode: 'KNOWLEDGE',
        attributionGuardEnabled: true,
        exposeAsOpenAiModel: true,
        enabled: true,
      },
    });

    const user = userEvent.setup();
    renderPage();

    expect(await screen.findByText('Ludi Twin')).toBeInTheDocument();
    await user.click(screen.getByRole('button', { name: 'digitalTwins.openStudio' }));

    expect(await screen.findByRole('tab', { name: 'digitalTwins.tabPublish' })).toBeInTheDocument();
  });
});
