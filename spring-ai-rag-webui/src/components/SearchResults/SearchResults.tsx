import { useTranslation } from 'react-i18next';
import styles from './SearchResults.module.css';
import { EmptyState, StatusBadge } from '../ui';
import { Search } from 'lucide-react';

export interface SearchResultItem {
  documentId: number | string;
  title?: string;
  content?: string;
  chunkText?: string;
  score?: number | string;
  fulltextScore?: number;
  vectorScore?: number;
  source?: string;
  originalFilename?: string;
  fileDirectoryPath?: string;
  indexedFilePath?: string;
  originalFilePath?: string;
  [key: string]: unknown;
}

interface SearchResultsProps {
  results: SearchResultItem[];
  query: string;
  onViewDirectory?: (path: string) => void;
  onViewIndexedFile?: (directoryPath: string, filePath: string) => void;
  onOpenOriginalFile?: (path: string) => void;
}

type MatchChannel = 'hybrid' | 'semantic' | 'keyword';

function hasPositiveScore(value: number | undefined): boolean {
  return typeof value === 'number' && Number.isFinite(value) && value > 0;
}

function resolveMatchChannel(
  result: SearchResultItem,
): MatchChannel | undefined {
  const hasVectorMatch = hasPositiveScore(result.vectorScore);
  const hasFulltextMatch = hasPositiveScore(result.fulltextScore);

  if (hasVectorMatch && hasFulltextMatch) return 'hybrid';
  if (hasVectorMatch) return 'semantic';
  if (hasFulltextMatch) return 'keyword';
  return undefined;
}

export function SearchResults({
  results,
  query,
  onViewDirectory,
  onViewIndexedFile,
  onOpenOriginalFile,
}: SearchResultsProps) {
  const { t } = useTranslation();

  if (results.length === 0) {
    return (
      <EmptyState>
        <Search className={styles.emptyIcon} size={24} aria-hidden="true" />
        <p>{t('search.noResults', { query })}</p>
        <p className={styles.emptyHint}>{t('search.emptyHint')}</p>
      </EmptyState>
    );
  }

  return (
    <div className={styles.container}>
      <div className={styles.count}>
        {t('search.resultsCount', { count: results.length, query })}
      </div>
      {results.map((result, index) => {
        const rank = index + 1;
        const matchChannel = resolveMatchChannel(result);
        const channelLabel = matchChannel
          ? t(`search.matchChannel.${matchChannel}`)
          : undefined;
        const indicatorTitle = channelLabel
          ? t('search.resultIndicatorTitle', { rank, channel: channelLabel })
          : undefined;
        const hasFileActions = Boolean(
          result.fileDirectoryPath
          || result.indexedFilePath
          || result.originalFilePath,
        );

        return (
          <div key={`${result.documentId}-${index}`} className={styles.result}>
            <div className={styles.header}>
              <span className={styles.titleGroup}>
                <span className={styles.rank}>{String(rank).padStart(2, '0')}</span>
                <span className={styles.title}>{result.title || `Document ${result.documentId}`}</span>
              </span>
              {channelLabel && (
                <StatusBadge
                  tone={matchChannel === 'hybrid' ? 'primary' : matchChannel === 'semantic' ? 'info' : 'neutral'}
                  title={indicatorTitle}
                >
                  {channelLabel}
                </StatusBadge>
              )}
            </div>
            <p className={styles.snippet}>{result.content || result.chunkText || ''}</p>
            {hasFileActions && (
              <div className={styles.provenance}>
                <span className={styles.sourceFilename}>
                  {result.originalFilename || t('search.originalPdfFallback')}
                </span>
                <div className={styles.sourceActions}>
                  {result.fileDirectoryPath && onViewDirectory && (
                    <button
                      type="button"
                      className={styles.sourceAction}
                      onClick={() => onViewDirectory(result.fileDirectoryPath!)}
                    >
                      {t('search.viewFileDirectory')}
                    </button>
                  )}
                  {result.fileDirectoryPath
                    && result.indexedFilePath
                    && onViewIndexedFile && (
                    <button
                      type="button"
                      className={styles.sourceAction}
                      onClick={() => onViewIndexedFile(
                        result.fileDirectoryPath!,
                        result.indexedFilePath!,
                      )}
                    >
                      {t('search.viewIndexedFile')}
                    </button>
                  )}
                  {result.originalFilePath && onOpenOriginalFile && (
                    <button
                      type="button"
                      className={styles.sourceAction}
                      onClick={() => onOpenOriginalFile(result.originalFilePath!)}
                    >
                      {t('search.openOriginalPdf')}
                    </button>
                  )}
                </div>
              </div>
            )}
          </div>
        );
      })}
    </div>
  );
}
