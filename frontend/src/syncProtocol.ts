export const ServerCommand = {
  OUTPUT: '0',
  SET_WINDOW_TITLE: '1',
  SET_PREFERENCES: '2',
  SYNC_META: '3',
  OUTPUT_SEQ: '4'
} as const;

export const ClientCommand = {
  INPUT: '0',
  RESIZE_TERMINAL: '1',
  PAUSE: '2',
  RESUME: '3'
} as const;

export interface SyncState {
  lastSeq: number | null;
  sessionEpoch: string | null;
}

export interface SequencedOutputFrame {
  seq: number | null;
  payload: Uint8Array;
}

export function createSyncState(): SyncState {
  return {
    lastSeq: null,
    sessionEpoch: null
  };
}

export function resetSyncState(state: SyncState): void {
  state.lastSeq = null;
  state.sessionEpoch = null;
}

export function buildWsUrl(wsBaseUrl: string, workspaceId: string): string {
  return `${wsBaseUrl}?arg=${encodeURIComponent(workspaceId)}&arg=agy&sync=1`;
}

export function buildHandshakePayload(
  columns: number,
  rows: number,
  state: Readonly<SyncState>
): string {
  const payload: {
    columns: number;
    rows: number;
    sync: true;
    lastSeq?: number;
    sessionEpoch?: string;
  } = {
    columns,
    rows,
    sync: true
  };

  if (state.lastSeq !== null && state.sessionEpoch !== null) {
    payload.lastSeq = state.lastSeq;
    payload.sessionEpoch = state.sessionEpoch;
  }

  return JSON.stringify(payload);
}

export function buildResumeFrame(state: Readonly<SyncState>): string {
  if (state.lastSeq !== null && state.sessionEpoch !== null) {
    return (
      ClientCommand.RESUME +
      JSON.stringify({
        lastSeq: state.lastSeq,
        sessionEpoch: state.sessionEpoch
      })
    );
  }
  return ClientCommand.RESUME;
}

export function decodeSequencedOutputFrame(bytes: Uint8Array): SequencedOutputFrame | null {
  if (bytes.length < 9 || bytes[0] !== ServerCommand.OUTPUT_SEQ.charCodeAt(0)) {
    return null;
  }
  const view = new DataView(bytes.buffer, bytes.byteOffset + 1, 8);
  const rawSeq = view.getBigUint64(0, false);
  const seq = rawSeq <= BigInt(Number.MAX_SAFE_INTEGER) ? Number(rawSeq) : null;
  return {
    seq,
    payload: bytes.subarray(9)
  };
}

export function applySequencedOutput(state: SyncState, seq: number | null): void {
  state.lastSeq = seq;
}

export function applySyncMeta(state: SyncState, rawJson: string): string | null {
  const trimmed = rawJson.trim();
  if (!trimmed) return null;

  let parsed: unknown;
  try {
    parsed = JSON.parse(trimmed);
  } catch {
    return null;
  }

  if (!parsed || typeof parsed !== 'object' || Array.isArray(parsed)) {
    return null;
  }

  const record = parsed as Record<string, unknown>;
  const mode = typeof record.mode === 'string' ? record.mode.trim() : null;

  if (mode === 'reset') {
    resetSyncState(state);
    return 'reset';
  }

  if (typeof record.epoch === 'string') {
    const epoch = record.epoch.trim();
    if (epoch.length > 0) {
      state.sessionEpoch = epoch;
    }
  }

  if (typeof record.seq === 'number' && Number.isSafeInteger(record.seq) && record.seq >= 0) {
    state.lastSeq = record.seq;
  }

  return mode;
}
