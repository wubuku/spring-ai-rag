import { useState } from 'react';
import { KeyRound, LockKeyhole } from 'lucide-react';
import { operatorClient } from '../domain/clientFactory';
import type { AuthenticatedOperator } from '../domain/operatorContract';
import { AttentionStrip, Button } from '../ui/primitives';

export function OperatorUnlockGate({
  onUnlocked,
}: {
  onUnlocked: (session: AuthenticatedOperator) => void;
}) {
  const [apiKey, setApiKey] = useState('');
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const submit = async () => {
    if (!apiKey.trim() || busy) return;
    setBusy(true);
    setError(null);
    try {
      const session = await operatorClient.authenticate(apiKey);
      setApiKey('');
      onUnlocked(session);
    } catch (err) {
      setApiKey('');
      setError(err instanceof Error ? err.message : '运营方身份校验失败');
    } finally {
      setBusy(false);
    }
  };

  return (
    <main className="grid min-h-screen place-items-center bg-[var(--background)] px-4 py-10 text-[var(--foreground)]">
      <section className="w-full max-w-[460px] rounded-[8px] border border-[var(--border)] bg-[var(--card)] p-6 shadow-sm">
        <div className="flex items-center gap-3">
          <span className="grid h-10 w-10 place-items-center rounded-[6px] bg-[var(--primary-soft)] text-[var(--primary-soft-foreground)]">
            <LockKeyhole className="h-5 w-5" />
          </span>
          <div>
            <h1 className="text-lg font-semibold">运营方控制台解锁</h1>
            <p className="mt-0.5 text-xs text-[var(--muted-foreground)]">
              仅接受 environment root 或已登记的运营方主体。
            </p>
          </div>
        </div>

        <form
          className="mt-6 space-y-4"
          onSubmit={(event) => {
            event.preventDefault();
            void submit();
          }}
        >
          <div>
            <label htmlFor="operator-api-key" className="block text-xs font-medium">
              运营方 API Key
            </label>
            <div className="relative mt-1.5">
              <KeyRound className="pointer-events-none absolute top-2.5 left-2.5 h-4 w-4 text-[var(--muted-foreground)]" />
              <input
                id="operator-api-key"
                data-testid="operator-api-key"
                type="password"
                autoComplete="off"
                spellCheck={false}
                value={apiKey}
                onChange={(event) => setApiKey(event.target.value)}
                placeholder="rag_sk_…"
                className="w-full rounded-[4px] border border-[var(--border-strong)] bg-[var(--background)] py-2 pr-3 pl-9 font-mono text-sm"
              />
            </div>
            <p className="mt-1.5 text-[11px] leading-4 text-[var(--muted-foreground)]">
              Key 仅驻留当前页面内存，刷新或退出即失效，不写入浏览器存储或 URL。
            </p>
          </div>

          {error && <AttentionStrip tone="danger" message={error} />}

          <Button
            type="submit"
            variant="primary"
            className="w-full"
            data-testid="operator-unlock-submit"
            disabled={!apiKey.trim() || busy}
          >
            {busy ? '正在校验身份…' : '解锁控制台'}
          </Button>
        </form>

        <div className="mt-5 border-t border-[var(--border)] pt-4 text-[11px] leading-4 text-[var(--muted-foreground)]">
          登录会依次校验当前身份与平台合规快照；普通租户业务 Key 无法进入运营控制台。
        </div>
      </section>
    </main>
  );
}
