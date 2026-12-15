import { useState, useRef, useEffect, useMemo } from 'react';
import { useTranslation } from 'react-i18next';
import { useQuery } from '@tanstack/react-query';
import { Link, useLocation, useNavigate, useParams } from 'react-router-dom';
import { useChatSSE } from '../hooks/useSSE';
import { ChatSidebar, useChatSessions } from '../components/ChatSidebar';
import { CollectionScopeSelector } from '../components/CollectionScopeSelector';
import { chatApi } from '../api/chat';
import { evaluationApi } from '../api/evaluation';
import { modelsApi } from '../api/models';
import { getSelectedModel, saveSelectedModel } from '../utils/modelPreference';
import type { ChatMode, ChatSource, CollectionScopeMode } from '../types/api';
import type {
  ChatDoneEvent,
  ChatErrorEvent,
  ChatToolResultEvent,
  ChatToolStartEvent,
} from '../hooks/useSSE';
import {
  canRetryFailure,
  failureCopy,
} from '../utils/failureClass';
import {
  readWorkspaceState,
  removeWorkspaceState,
  writeWorkspaceState,
} from '../utils/workspaceState';
import { useImeComposition } from '../utils/ime';
import { beginBackgroundActivity } from '../utils/backgroundActivity';
import { CHAT_TITLE_PREVIEW_LENGTH, truncate } from '../utils/text';
import styles from './Chat.module.css';
import { ChevronDown, PanelLeft, ThumbsUp, ThumbsDown } from 'lucide-react';
import { EmptyState, IconButton, PageHeader, QueryErrorBanner } from '../components/ui';
import { Button } from '../components/Button';
import { useToast } from '../components/Toast';

interface Message {
  id: string;
  role: 'user' | 'assistant';
  content: string;
  sources?: ChatSource[];
  mode?: ChatMode;
  toolActivity?: ChatToolActivity[];
  isStreaming?: boolean;
  /** `incomplete` 表示这条回答没有收到正常的结束信号，不能渲染成完整回答。 */
  outcome?: 'complete' | 'incomplete';
  /** 整轮失败（不是"回答被截断"），内容区是本地化错误文案。 */
  failed?: boolean;
}

interface ChatToolActivity {
  id: string;
  tool: string;
  query?: string;
  resultCount?: number;
  elapsedMs?: number;
  status: 'running' | 'complete';
}

/**
 * 一次失败的可复述摘要，供重试横幅使用。
 *
 * 只有分类文案：聊天流失败时服务端原文不是给终端用户看的（供应商内部
 * 错误、`HTTP 503` 之类的传输字符串），因此没有分类时统一退到一句
 * 本地化的"流中断了"，而不是把原始 message 贴在气泡里。
 */
interface TurnFailure {
  message: string;
  retryable: boolean;
}

function describeTurnFailure(
  t: (key: string) => string,
  event?: ChatErrorEvent,
): string {
  return failureCopy(t, {
    failureClass: event?.failureClass,
    reason: event?.reason,
  }, 'chat.streamFailed');
}

function readChatContext(search: string) {
  const params = new URLSearchParams(search);
  const modeParam = params.get('mode');
  const mode: ChatMode =
    modeParam === 'AGENT' || modeParam === 'PLAIN' ? modeParam : 'KNOWLEDGE';
  const scopeParam = params.get('scopeMode');
  const scopeMode: CollectionScopeMode =
    scopeParam === 'ANY_COLLECTION' || scopeParam === 'SELECTED_COLLECTIONS'
      ? scopeParam
      : 'CALLER_VISIBLE';
  return {
    mode,
    scopeMode,
    selectedCollectionKeys: mode === 'PLAIN'
      ? []
      : params.getAll('collectionKey').filter(Boolean).sort(),
  };
}

export function Chat() {
  const { t } = useTranslation();
  const navigate = useNavigate();
  const location = useLocation();
  const { sessionId } = useParams();
  const urlContext = useMemo(
    () => readChatContext(location.search),
    [location.search],
  );
  const [messages, setMessages] = useState<Message[]>([]);
  const conversationId = sessionId || undefined;
  const draftKey = `chat-draft:${conversationId ?? 'new'}`;
  const [input, setInput] = useState(() =>
    readWorkspaceState(draftKey, (value): value is string => typeof value === 'string') ?? '');
  const [scopeMode, setScopeMode] =
    useState<CollectionScopeMode>(urlContext.scopeMode);
  const [selectedCollectionKeys, setSelectedCollectionKeys] =
    useState<string[]>(urlContext.selectedCollectionKeys);
  const [selectedModel, setSelectedModel] = useState<string>(getSelectedModel());
  const [mode, setMode] = useState<ChatMode>(urlContext.mode);
  const [showSidebar, setShowSidebar] = useState(false);
  const [showExportMenu, setShowExportMenu] = useState(false);
  const bottomRef = useRef<HTMLDivElement>(null);
  const textareaRef = useRef<HTMLTextAreaElement>(null);
  const ime = useImeComposition();
  const activeTurnIdRef = useRef<string | undefined>(undefined);
  const lastSentMessageRef = useRef<string | undefined>(undefined);
  const skipHistoryLoadForSessionRef = useRef<string | undefined>(undefined);
  const draftKeyRef = useRef(draftKey);
  const credentialDraftWarnedRef = useRef(false);
  const { addSession } = useChatSessions();
  const addSessionRef = useRef(addSession);
  addSessionRef.current = addSession;
  const { showToast } = useToast();
  const [turnFailure, setTurnFailure] = useState<TurnFailure | null>(null);

  const { data: modelsData, isError: modelsError, refetch: refetchModels } = useQuery({
    queryKey: ['chat-models'],
    queryFn: async () => {
      const res = await modelsApi.list();
      return res.data;
    },
  });
  const availableModels = modelsData?.models.filter(model => model.available) ?? [];
  const effectiveSelectedModel =
    availableModels.find(model => model.ref === selectedModel)?.ref ??
    availableModels.find(model => model.ref === modelsData?.defaultModel)?.ref ??
    availableModels[0]?.ref ??
    '';
  // Batch 919. The chain above has three steps and only the first one is the
  // user's own choice. When it misses, `send()` below dispatches the message to
  // a model nobody picked — the select visibly moves, but "the control changed"
  // is not "here is why this prompt is going to another provider". Batch 917
  // turned the first step into a path the product actually walks (an unresolved
  // `${PLACEHOLDER}` credential flips `available` to false), so this is a real
  // route rather than a theoretical one.
  //
  // Reported as `null` — rather than as a boolean plus a separate ref — so the
  // value cannot drift out of step with the condition that produced it.
  const substitutedModel =
    selectedModel.length > 0 &&
    !availableModels.some(model => model.ref === selectedModel) &&
    effectiveSelectedModel.length > 0
      ? effectiveSelectedModel
      : null;

  const { send, isConnected, stop } = useChatSSE({
    onChunk: (content: string) => {
      setMessages(prev => {
        const lastMsg = prev[prev.length - 1];
        if (lastMsg?.isStreaming) {
          return prev.map(msg =>
            msg.id === lastMsg.id
              ? { ...msg, content: msg.content + content }
              : msg
          );
        }
        return prev;
      });
    },
    onSources: (sources, nextSessionId) => {
      setMessages(prev => {
        const lastMsg = prev[prev.length - 1];
        if (lastMsg?.isStreaming) {
          return prev.map(msg => (msg.id === lastMsg.id ? { ...msg, sources } : msg));
        }
        return prev;
      });
      // Keep the in-flight turn visible until the terminal `done` event.
      // Navigating here would race the history effect and can erase fast streams.
      void nextSessionId;
    },
    onToolStart: (event: ChatToolStartEvent) => {
      setMessages(prev => {
        const lastMsg = prev[prev.length - 1];
        if (!lastMsg?.isStreaming) return prev;
        const activity: ChatToolActivity = {
          id: event.toolCallId ?? crypto.randomUUID(),
          tool: event.tool,
          query: event.query,
          status: 'running',
        };
        return prev.map(msg => msg.id === lastMsg.id
          ? { ...msg, toolActivity: [...(msg.toolActivity ?? []), activity] }
          : msg);
      });
    },
    onToolResult: (event: ChatToolResultEvent) => {
      setMessages(prev => {
        const lastMsg = prev[prev.length - 1];
        if (!lastMsg?.isStreaming) return prev;
        return prev.map(msg => {
          if (msg.id !== lastMsg.id) return msg;
          const activities = msg.toolActivity ?? [];
          const targetId = event.toolCallId
            ? event.toolCallId
            : activities.find(activity =>
                activity.tool === event.tool
                && activity.status === 'running')?.id;
          return {
            ...msg,
            toolActivity: activities.map(activity =>
              activity.id === targetId
                ? {
                    ...activity,
                    resultCount: event.resultCount,
                    elapsedMs: event.elapsedMs,
                    status: 'complete' as const,
                  }
                : activity),
          };
        });
      });
    },
    onTurnClaimed: (turnId: string) => {
      activeTurnIdRef.current = turnId;
    },
    onRetry: () => {
      // 断线续传（Last-Event-ID）只补缺失事件，服务端不会重发已投递的正文与来源。
      // 这里若清空 content/sources，续传成功后回答会变成空白；重复事件由 useSSE
      // 的 sequence 去重兜底。只清掉工具活动的"进行中"状态，避免它永远卡在搜索中。
      setMessages(prev => prev.map(msg =>
        msg.isStreaming ? { ...msg, toolActivity: undefined } : msg));
    },
    onError: (_error, event) => {
      // A bounded idempotency conflict is safe to retry manually. Keep the
      // original prompt so the retry入口 does not make the user retype it.
      if (!canRetryFailure({ failureClass: event?.failureClass })) {
        lastSentMessageRef.current = undefined;
      }
      const copy = describeTurnFailure(t, event);
      setTurnFailure({
        message: copy,
        retryable: canRetryFailure({ failureClass: event?.failureClass }),
      });
      setMessages(prev => {
        const lastMsg = prev[prev.length - 1];
        if (lastMsg?.isStreaming) {
          return [
            ...prev.slice(0, -1),
            { ...lastMsg, content: copy, isStreaming: false, failed: true },
          ];
        }
        return prev;
      });
    },
    onDone: (event: ChatDoneEvent) => {
      setMessages(prev =>
        prev.map(msg => (msg.isStreaming
          ? { ...msg, isStreaming: false, outcome: event.status }
          : msg))
      );
      // 不完整回答不是成功：保留重试入口，并且不清掉 lastSentMessageRef，
      // 用户点一下就能重发同一轮问题。
      if (event.status === 'incomplete') {
        setTurnFailure({ message: t('chat.incompleteHint'), retryable: true });
      } else {
        setTurnFailure(null);
        lastSentMessageRef.current = undefined;
      }
      if (event.sessionId && event.sessionId !== conversationId) {
        skipHistoryLoadForSessionRef.current = event.sessionId;
        navigate(
          `/chat/${encodeURIComponent(event.sessionId)}${location.search}`,
          { replace: true },
        );
      }
      activeTurnIdRef.current = undefined;
    },
  });

  // 更新提示不在流式回答中途出现：此刻点“刷新”正是唯一会丢失这轮回答的操作。
  useEffect(() => {
    if (!isConnected) return;
    return beginBackgroundActivity();
  }, [isConnected]);

  useEffect(() => {
    let active = true;
    if (!conversationId) {
      setMessages([]);
      return () => {
        active = false;
      };
    }

    if (skipHistoryLoadForSessionRef.current === conversationId) {
      skipHistoryLoadForSessionRef.current = undefined;
      return () => {
        active = false;
      };
    }

    chatApi.getHistory(conversationId)
      .then(response => {
        if (!active) return;
        const historyMessages = [...response.data].reverse().flatMap(record => [
          {
            id: `history-${record.id}-user`,
            role: 'user' as const,
            content: record.userMessage,
          },
          {
            id: `history-${record.id}-assistant`,
            role: 'assistant' as const,
            content: record.aiResponse,
            sources: record.sources,
            mode: record.mode,
          },
        ]);
        setMessages(historyMessages);
      })
      .catch(() => {
        if (active) setMessages([]);
      });

    return () => {
      active = false;
    };
  }, [conversationId]);

  useEffect(() => {
    setMode(urlContext.mode);
    setScopeMode(urlContext.scopeMode);
    setSelectedCollectionKeys(urlContext.selectedCollectionKeys);
  }, [urlContext]);

  useEffect(() => {
    setInput(
      readWorkspaceState(draftKey, (value): value is string => typeof value === 'string') ?? '',
    );
  }, [draftKey]);

  useEffect(() => {
    if (draftKeyRef.current !== draftKey) {
      draftKeyRef.current = draftKey;
      return;
    }
    if (input) {
      const outcome = writeWorkspaceState(draftKey, input);
      // 草稿随每次按键重写，所以只在"能存 → 不能存"的跃迁上提示一次；
      // 否则用户每敲一个字符就会挨一次 toast。
      if (outcome === 'looks-like-credential') {
        if (!credentialDraftWarnedRef.current) {
          credentialDraftWarnedRef.current = true;
          showToast(t('common.draftNotSavedCredential'), 'error');
        }
      } else {
        credentialDraftWarnedRef.current = false;
      }
    } else {
      credentialDraftWarnedRef.current = false;
      removeWorkspaceState(draftKey);
    }
  }, [draftKey, input, showToast, t]);

  useEffect(() => {
    // 空会话也有一个底部哨兵；挂载时滚动它会把外层 <main> 一起卷动，
    // 导致页头钻到固定菜单下面。只在确有消息时跟随回答，并且只滚动
    // 最近的消息容器，不改变外层页面的位置。
    if (messages.length === 0) return;
    bottomRef.current?.scrollIntoView({ behavior: 'smooth', block: 'nearest' });
  }, [messages]);

  useEffect(() => {
    if (conversationId && messages.length > 0) {
      const userMsg = messages.find(m => m.role === 'user');
      if (userMsg) {
        addSessionRef.current(conversationId, truncate(
          userMsg.content,
          CHAT_TITLE_PREVIEW_LENGTH,
        ));
      }
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [conversationId, messages.length]);

  /** 本轮请求的固定选项；重发同一问题时必须逐字一致。 */
  const turnRequest = (message: string) => ({
    message,
    sessionId: conversationId,
    model: effectiveSelectedModel || undefined,
    mode,
    collectionScopeMode: mode !== 'PLAIN' ? scopeMode : undefined,
    collectionKeys: mode !== 'PLAIN' && scopeMode === 'SELECTED_COLLECTIONS'
      ? [...selectedCollectionKeys].sort()
      : undefined,
  });

  const handleSend = () => {
    if (!input.trim()
        || isConnected
        || (mode !== 'PLAIN'
          && scopeMode === 'SELECTED_COLLECTIONS'
          && selectedCollectionKeys.length === 0)) {
      return;
    }
    const userMsg = input.trim();
    setInput('');
    removeWorkspaceState(draftKey);
    setTurnFailure(null);
    lastSentMessageRef.current = userMsg;
    const newId = crypto.randomUUID();
    setMessages(prev => [
      ...prev,
      { id: newId, role: 'user', content: userMsg },
      { id: crypto.randomUUID(), role: 'assistant', content: '', isStreaming: true },
    ]);
    send(turnRequest(userMsg));
  };

  /**
   * 重试入口：把失败/不完整的那条回答换成一个新的流式占位，重发同一轮问题。
   * 用户消息保留在原地，因此不会出现同一个问题被复制两遍。
   */
  const handleRetryTurn = () => {
    const prompt = lastSentMessageRef.current;
    if (!prompt || isConnected) return;
    setTurnFailure(null);
    setMessages(prev => {
      const next = [...prev];
      const last = next[next.length - 1];
      if (last?.role === 'assistant' && (last.failed || last.outcome === 'incomplete')) {
        next.pop();
      }
      return [
        ...next,
        { id: crypto.randomUUID(), role: 'assistant', content: '', isStreaming: true },
      ];
    });
    send(turnRequest(prompt));
  };

  const handleStop = () => {
    stop();
    if (lastSentMessageRef.current) {
      setInput(lastSentMessageRef.current);
    }
    setMessages(prev =>
      prev.map(msg =>
        msg.isStreaming
          ? {
              ...msg,
              isStreaming: false,
              toolActivity: msg.toolActivity?.map(activity =>
                activity.status === 'running'
                  ? { ...activity, status: 'complete' as const }
                  : activity),
            }
          : msg));
  };

  const submitFeedback = async (type: 'THUMBS_UP' | 'THUMBS_DOWN', queryHint?: string) => {
    try {
      await evaluationApi.submitFeedback({
        sessionId: conversationId,
        query: queryHint,
        feedbackType: type,
      });
    } catch {
      // 点赞是用户明确表达的一个判断。请求失败时静默，界面和点之前一模一样，
      // 用户会以为"系统收到了但没什么反应"或者干脆以为自己点歪了，
      // 而这条反馈已经没了。
      showToast(t('chat.feedbackError'), 'error');
    }
  };

  const handleKeyDown = (e: React.KeyboardEvent<HTMLTextAreaElement>) => {
    if (e.key !== 'Enter' || ime.isComposing(e)) {
      return;
    }
    if (!e.shiftKey) {
      e.preventDefault();
      handleSend();
    }
  };

  const handleNewChat = () => {
    navigate(`/chat${location.search}`);
    setShowSidebar(false);
  };

  const handleExport = async (format: 'json' | 'md') => {
    setShowExportMenu(false);
    if (!conversationId) return;
    try {
      const blob = await chatApi.exportConversation(conversationId, format);
      const url = URL.createObjectURL(blob);
      const a = document.createElement('a');
      a.href = url;
      a.download = `conversation-${conversationId}.${format}`;
      document.body.appendChild(a);
      a.click();
      document.body.removeChild(a);
      URL.revokeObjectURL(url);
    } catch {
      // 点了"导出"却什么都没发生、也没有任何解释，是最容易被当成"这个功能坏了"
      // 的一种失败——文件下载没有可见的产物可以对照。
      showToast(t('chat.exportError'), 'error');
    }
  };

  const handleSelectSession = (sessionId: string) => {
    navigate(`/chat/${encodeURIComponent(sessionId)}${location.search}`);
    setShowSidebar(false);
  };

  const updateContext = (
    nextMode: ChatMode,
    nextScopeMode: CollectionScopeMode,
    nextCollectionKeys: string[],
  ) => {
    const normalizedCollectionKeys = nextMode === 'PLAIN'
      ? []
      : [...nextCollectionKeys].sort();
    setMode(nextMode);
    setScopeMode(nextScopeMode);
    setSelectedCollectionKeys(normalizedCollectionKeys);

    const params = new URLSearchParams();
    if (nextMode !== 'KNOWLEDGE') params.set('mode', nextMode);
    if (nextMode !== 'PLAIN') {
      if (nextScopeMode !== 'CALLER_VISIBLE') {
        params.set('scopeMode', nextScopeMode);
      }
      if (nextScopeMode === 'SELECTED_COLLECTIONS') {
        normalizedCollectionKeys.forEach(key => params.append('collectionKey', key));
      }
    }
    const search = params.toString();
    navigate(
      `${location.pathname}${search ? `?${search}` : ''}`,
      { replace: true },
    );
  };

  const handleInput = (e: React.ChangeEvent<HTMLTextAreaElement>) => {
    setInput(e.target.value);
    const textarea = e.target;
    textarea.style.height = 'auto';
    textarea.style.height = `${Math.min(textarea.scrollHeight, 120)}px`;
  };

  return (
    <div className={styles.layout}>
      {showSidebar && (
        <ChatSidebar
          currentSessionId={conversationId}
          onSelectSession={handleSelectSession}
          onNewChat={handleNewChat}
        />
      )}
      <div className={styles.container}>
        <PageHeader
          title={t('chat.title')}
          leading={
            <IconButton
              label={t('chat.history')}
              onClick={() => setShowSidebar(!showSidebar)}
              aria-expanded={showSidebar}
            >
              <PanelLeft size={18} aria-hidden="true" />
            </IconButton>
          }
          actions={
            messages.length > 0 ? (
              <>
                <div className={styles.exportWrapper}>
                <Button
                  variant="secondary"
                  type="button"
                  onClick={() => setShowExportMenu(!showExportMenu)}
                  className={styles.exportBtn}
                  aria-haspopup="menu"
                  aria-expanded={showExportMenu}
                >
                  {t('chat.export')}
                  <ChevronDown size={14} aria-hidden="true" />
                </Button>
                {showExportMenu && (
                  <div className={styles.exportMenu}>
                    <button onClick={() => handleExport('json')}>{t('chat.exportJson')}</button>
                    <button onClick={() => handleExport('md')}>{t('chat.exportMarkdown')}</button>
                  </div>
                )}
              </div>
                <Button variant="primary" onClick={handleNewChat}>
                  {t('chat.newChat')}
                </Button>
              </>
            ) : undefined
          } description={t('chat.subtitle')} />

        <div className={styles.chatBody}>
          <div className={styles.conversationColumn}>
        <div className={styles.messages}>
          {messages.length === 0 && (
            <EmptyState align="center">
              <p>{t('chat.noMessages')}</p>
              <p className={styles.hint}>
                {t('chat.hint')}
              </p>
            </EmptyState>
          )}

          {messages.map(msg => (
            <div
              key={msg.id}
              className={`${styles.msg} ${msg.role === 'user' ? styles.user : styles.assistant}`}
            >
              <div className={styles.role}>{msg.role === 'user' ? t('common.you') : t('common.assistant')}</div>
              <div
                className={`${styles.content} ${msg.failed ? styles.failedContent : ''}`}
                aria-live={msg.role === 'assistant' && msg.isStreaming ? 'polite' : undefined}
                aria-atomic={msg.role === 'assistant' && msg.isStreaming ? false : undefined}
                data-testid={
                  msg.role === 'assistant' && msg.isStreaming
                    ? 'chat-streaming-content'
                    : undefined
                }
              >
                {msg.content}
                {msg.isStreaming && <span className={styles.cursor}>|</span>}
              </div>
              {msg.outcome === 'incomplete' && (
                <span className={styles.incompleteBadge} role="status">
                  {t('chat.incompleteBadge')}
                </span>
              )}
              {msg.sources && msg.sources.length > 0 && (
                <div className={styles.sources}>
                  <strong>{t('chat.sources')}:</strong>
                  {msg.sources.map((s, i) => (
                    <Link
                      key={s.citationId ?? `${s.documentId}-${i}`}
                      className={styles.source}
                      to={s.documentId != null
                        ? `/documents?previewDocumentId=${encodeURIComponent(String(s.documentId))}`
                        : `/documents?keyword=${encodeURIComponent(s.title ?? '')}`}
                    >
                      <span className={styles.citationId}>{s.citationId ?? `[S${i + 1}]`}</span>
                      <span>{s.title ?? t('chat.untitledSource')}</span>
                      {s.collectionKey && (
                        <span className={styles.sourceMeta}> · {s.collectionKey}</span>
                      )}
                      {s.documentType && (
                        <span className={styles.sourceMeta}> · {s.documentType}</span>
                      )}
                    </Link>
                  ))}
                </div>
              )}
              {msg.toolActivity && msg.toolActivity.length > 0 && (
                <div className={styles.toolActivity} aria-label={t('chat.toolActivity')}>
                  <strong>{t('chat.toolActivity')}:</strong>
                  {msg.toolActivity.map(activity => (
                    <span key={activity.id} className={styles.toolItem}>
                      {activity.status === 'running'
                        ? t('chat.toolSearching')
                        : t('chat.toolFinished', {
                            count: activity.resultCount ?? 0,
                            ms: activity.elapsedMs ?? 0,
                          })}
                      {activity.query ? `: ${activity.query}` : ''}
                    </span>
                  ))}
                </div>
              )}
              {msg.role === 'assistant'
                && !msg.isStreaming
                && !msg.failed
                && msg.outcome !== 'incomplete'
                && msg.content && (
                <div className={styles.feedbackRow}>
                  <button
                    type="button"
                    className={styles.feedbackBtn}
                    title={t('evaluation.thumbsUp')}
                    aria-label={t('evaluation.thumbsUp')}
                    onClick={() => {
                      const prevUser = [...messages].reverse().find(m => m.role === 'user');
                      submitFeedback('THUMBS_UP', prevUser?.content);
                    }}
                  >
                    <ThumbsUp size={16} aria-hidden="true" />
                  </button>
                  <button
                    type="button"
                    className={styles.feedbackBtn}
                    title={t('evaluation.thumbsDown')}
                    aria-label={t('evaluation.thumbsDown')}
                    onClick={() => {
                      const prevUser = [...messages].reverse().find(m => m.role === 'user');
                      submitFeedback('THUMBS_DOWN', prevUser?.content);
                    }}
                  >
                    <ThumbsDown size={16} aria-hidden="true" />
                  </button>
                </div>
              )}
            </div>
          ))}
          <div ref={bottomRef} />
        </div>

        <div className={styles.composer}>
          {turnFailure && (
            <QueryErrorBanner
              onRetry={turnFailure.retryable ? handleRetryTurn : undefined}
              retryLabel={t('common.retry')}
            >
              {turnFailure.message}
            </QueryErrorBanner>
          )}
          <div className={styles.inputRow}>
            <textarea
              ref={textareaRef}
              value={input}
              onChange={handleInput}
              onCompositionStart={ime.handleCompositionStart}
              onCompositionEnd={ime.handleCompositionEnd}
              onKeyDown={handleKeyDown}
              placeholder={t('chat.placeholder')}
              aria-label={t('chat.inputLabel')}
              // 流式期间用 readOnly 而不是 disabled：disabled 元素不可聚焦，
              // 回车发送后焦点会掉回 body，键盘用户会在回答生成中途"失联"。
              readOnly={isConnected}
              className={styles.input}
              rows={1}
            />
            <button
              onClick={isConnected ? handleStop : handleSend}
              // 同理，流式结束瞬间按钮会从"停止"变回禁用的"发送"；用
              // aria-disabled 保留在 Tab 顺序里，焦点不会被浏览器丢弃。
              aria-disabled={
                isConnected
                  ? false
                  : !input.trim()
                    || (mode !== 'PLAIN'
                      && scopeMode === 'SELECTED_COLLECTIONS'
                      && selectedCollectionKeys.length === 0)
              }
              className={styles.sendBtn}
            >
              {isConnected ? t('chat.stop') : t('chat.send')}
            </button>
          </div>
        </div>
          </div>
          <section className={styles.contextPanel} aria-label={t('chat.contextLabel')}>
            <h2 className={styles.contextTitle}>{t('chat.contextLabel')}</h2>
            {/* 模型加载失败和模型替代提示与模型选择同处上下文面板，
                但不塞进每个 label/select 的紧凑控件单元。 */}
            {modelsError && (
              <QueryErrorBanner
                onRetry={() => void refetchModels()}
                retryLabel={t('common.retry')}
              >
                {t('chat.modelsLoadFailed')}
              </QueryErrorBanner>
            )}
            {substitutedModel && (
              <QueryErrorBanner>
                {t('chat.modelSubstituted', {
                  previous: selectedModel,
                  model: substitutedModel,
                })}
              </QueryErrorBanner>
            )}
            <div className={styles.contextRow}>
              <div className={styles.contextControl}>
                <label htmlFor="chat-mode" className={styles.contextLabel}>
                  {t('chat.mode')}
                </label>
                <select
                  id="chat-mode"
                  className={styles.contextSelect}
                  value={mode}
                  onChange={event => updateContext(
                    event.target.value as ChatMode,
                    scopeMode,
                    selectedCollectionKeys,
                  )}
                  disabled={isConnected}
                  data-testid="chat-mode-select"
                >
                  <option value="KNOWLEDGE">{t('chat.modeKnowledge')}</option>
                  <option
                    value="AGENT"
                    disabled={!availableModels.some(model => model.capabilities?.toolCalling === true)}
                  >
                    {t('chat.modeAgent')}
                  </option>
                  <option value="PLAIN">{t('chat.modePlain')}</option>
                </select>
              </div>
              <div className={styles.contextControl}>
                <label htmlFor="chat-model" className={styles.contextLabel}>
                  {t('chat.model')}
                </label>
                <select
                  id="chat-model"
                  className={styles.contextSelect}
                  value={effectiveSelectedModel}
                  onChange={event => {
                    const modelRef = event.target.value;
                    setSelectedModel(modelRef);
                    saveSelectedModel(modelRef);
                  }}
                  disabled={isConnected || availableModels.length === 0}
                  data-testid="chat-model-select"
                >
                  {availableModels.map(model => (
                    <option key={model.ref} value={model.ref}>
                      {model.providerName}: {model.name}
                    </option>
                  ))}
                </select>
              </div>
              {mode !== 'PLAIN' && (
                <div className={styles.scopeControl}>
                  <CollectionScopeSelector
                    idPrefix="chat"
                    mode={scopeMode}
                    selectedKeys={selectedCollectionKeys}
                    onModeChange={next => updateContext(mode, next, selectedCollectionKeys)}
                    onSelectedKeysChange={next => updateContext(mode, scopeMode, next)}
                    disabled={isConnected}
                  />
                </div>
              )}
            </div>
          </section>
        </div>
      </div>
    </div>
  );
}
