type Listener = () => void;

let credential: string | null = null;
const listeners = new Set<Listener>();

function emit(): void {
  for (const listener of listeners) {
    listener();
  }
}

export function getOperatorCredential(): string | null {
  return credential;
}

export function setOperatorCredential(value: string): void {
  const normalized = value.trim();
  if (!normalized) {
    throw new Error('运营方 API Key 不能为空');
  }
  credential = normalized;
  emit();
}

export function clearOperatorCredential(): void {
  if (credential !== null) {
    credential = null;
    emit();
  }
}

export function subscribeOperatorCredential(listener: Listener): () => void {
  listeners.add(listener);
  return () => listeners.delete(listener);
}
