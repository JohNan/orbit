import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  ClientCommand,
  ServerCommand,
  applySequencedOutput,
  applySyncMeta,
  buildHandshakePayload,
  buildResumeFrame,
  buildWsUrl,
  createSyncState,
  decodeSequencedOutputFrame,
  resetSyncState
} from '../src/syncProtocol.ts';

function encodeSequencedFrame(seq: bigint, text: string, commandByte = ServerCommand.OUTPUT_SEQ.charCodeAt(0)): Uint8Array {
  const payload = new TextEncoder().encode(text);
  const frame = new Uint8Array(9 + payload.length);
  frame[0] = commandByte;
  const view = new DataView(frame.buffer, frame.byteOffset + 1, 8);
  view.setBigUint64(0, seq, false);
  frame.set(payload, 9);
  return frame;
}

describe('syncProtocol', () => {
  it('builds WebSocket URL with encoded workspace and sync=1', () => {
    assert.equal(
      buildWsUrl('wss://example.com/ws', 'my project/1'),
      'wss://example.com/ws?arg=my%20project%2F1&arg=agy&sync=1'
    );
  });

  it('builds handshake payload omitting sync metadata until both lastSeq and sessionEpoch exist', () => {
    const state = createSyncState();
    assert.equal(
      buildHandshakePayload(120, 40, state),
      JSON.stringify({ columns: 120, rows: 40, sync: true })
    );

    state.lastSeq = 42;
    assert.equal(
      buildHandshakePayload(120, 40, state),
      JSON.stringify({ columns: 120, rows: 40, sync: true })
    );

    state.lastSeq = null;
    state.sessionEpoch = 'ep-1';
    assert.equal(
      buildHandshakePayload(120, 40, state),
      JSON.stringify({ columns: 120, rows: 40, sync: true })
    );

    state.lastSeq = 42;
    assert.equal(
      buildHandshakePayload(120, 40, state),
      JSON.stringify({
        columns: 120,
        rows: 40,
        sync: true,
        lastSeq: 42,
        sessionEpoch: 'ep-1'
      })
    );
  });

  it('builds resume frame with metadata only when synced', () => {
    const state = createSyncState();
    assert.equal(buildResumeFrame(state), ClientCommand.RESUME);

    state.lastSeq = 99;
    assert.equal(buildResumeFrame(state), ClientCommand.RESUME);

    state.sessionEpoch = '1700-2';
    assert.equal(
      buildResumeFrame(state),
      '3' + JSON.stringify({ lastSeq: 99, sessionEpoch: '1700-2' })
    );

    resetSyncState(state);
    assert.equal(buildResumeFrame(state), ClientCommand.RESUME);
  });

  it('decodes 8-byte big-endian SERVER_OUTPUT_SEQ frames including >2^32, MAX_SAFE_INTEGER, non-zero byteOffset, and overflow', () => {
    const small = encodeSequencedFrame(42n, 'hello');
    const decodedSmall = decodeSequencedOutputFrame(small);
    assert.ok(decodedSmall);
    assert.equal(decodedSmall.seq, 42);
    assert.equal(new TextDecoder().decode(decodedSmall.payload), 'hello');

    const over32 = 0x1_0000_0005n;
    const decodedOver32 = decodeSequencedOutputFrame(encodeSequencedFrame(over32, 'world'));
    assert.ok(decodedOver32);
    assert.equal(decodedOver32.seq, Number(over32));
    assert.equal(new TextDecoder().decode(decodedOver32.payload), 'world');

    const maxSafe = BigInt(Number.MAX_SAFE_INTEGER);
    const decodedMaxSafe = decodeSequencedOutputFrame(encodeSequencedFrame(maxSafe, ''));
    assert.ok(decodedMaxSafe);
    assert.equal(decodedMaxSafe.seq, Number.MAX_SAFE_INTEGER);
    assert.equal(decodedMaxSafe.payload.length, 0);

    // Non-zero byteOffset view
    const raw = encodeSequencedFrame(123n, 'offset');
    const padded = new Uint8Array(raw.length + 5);
    padded.set(raw, 3);
    const sliced = padded.subarray(3, 3 + raw.length);
    const decodedSlice = decodeSequencedOutputFrame(sliced);
    assert.ok(decodedSlice);
    assert.equal(decodedSlice.seq, 123);
    assert.equal(new TextDecoder().decode(decodedSlice.payload), 'offset');

    // Overflow > Number.MAX_SAFE_INTEGER yields seq: null
    const overflow = maxSafe + 1n;
    const decodedOverflow = decodeSequencedOutputFrame(encodeSequencedFrame(overflow, 'x'));
    assert.ok(decodedOverflow);
    assert.equal(decodedOverflow.seq, null);
    assert.equal(new TextDecoder().decode(decodedOverflow.payload), 'x');

    // Reject short or wrong command prefix
    assert.equal(decodeSequencedOutputFrame(new Uint8Array(8)), null);
    assert.equal(
      decodeSequencedOutputFrame(encodeSequencedFrame(1n, 'bad', ServerCommand.OUTPUT.charCodeAt(0))),
      null
    );
  });

  it('handles SERVER_SYNC_META snapshot, delta, reset, and invalid inputs', () => {
    const state = createSyncState();

    assert.equal(
      applySyncMeta(state, JSON.stringify({ epoch: ' ep-1 ', seq: 10, mode: 'snapshot' })),
      'snapshot'
    );
    assert.deepEqual(state, { sessionEpoch: 'ep-1', lastSeq: 10 });

    applySequencedOutput(state, 15);
    assert.deepEqual(state, { sessionEpoch: 'ep-1', lastSeq: 15 });

    assert.equal(
      applySyncMeta(state, JSON.stringify({ epoch: 'ep-1', seq: 18, mode: 'delta' })),
      'delta'
    );
    assert.deepEqual(state, { sessionEpoch: 'ep-1', lastSeq: 18 });

    // Malformed / invalid payloads do not mutate state
    assert.equal(applySyncMeta(state, ''), null);
    assert.equal(applySyncMeta(state, '{not-json'), null);
    assert.equal(applySyncMeta(state, '[]'), null);
    assert.equal(applySyncMeta(state, JSON.stringify({ epoch: '   ', seq: -5, mode: 'delta' })), 'delta');
    assert.deepEqual(state, { sessionEpoch: 'ep-1', lastSeq: 18 });

    // Reset clears both lastSeq and sessionEpoch
    assert.equal(
      applySyncMeta(state, JSON.stringify({ epoch: 'ep-2', seq: 19, mode: 'reset' })),
      'reset'
    );
    assert.deepEqual(state, { sessionEpoch: null, lastSeq: null });

    // Sequenced output after reset without snapshot still omits metadata until epoch is established
    applySequencedOutput(state, 100);
    assert.equal(
      buildHandshakePayload(80, 24, state),
      JSON.stringify({ columns: 80, rows: 24, sync: true })
    );
    assert.equal(buildResumeFrame(state), ClientCommand.RESUME);
  });
});
