import { describe, it } from 'node:test';
import assert from 'node:assert/strict';
import {
  parseWorkspaceFromSearch,
  resolveInitialWorkspaces,
  stripWorkspaceQueryParam,
  sanitizeDeepLinkWorkspaceId
} from '../src/deepLink.ts';

describe('deepLink', () => {
  it('sanitizes valid workspace IDs and rejects unsafe values', () => {
    assert.equal(sanitizeDeepLinkWorkspaceId('  ghorbit  '), 'ghorbit');
    assert.equal(sanitizeDeepLinkWorkspaceId('my repo'), 'my repo');
    assert.equal(sanitizeDeepLinkWorkspaceId('a'.repeat(128)), 'a'.repeat(128));

    assert.equal(sanitizeDeepLinkWorkspaceId(null), null);
    assert.equal(sanitizeDeepLinkWorkspaceId(undefined), null);
    assert.equal(sanitizeDeepLinkWorkspaceId(''), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('   '), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('.'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('..'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('../escape'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('a/b'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('a\\b'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('bad\nid'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('bad\u0000id'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('bad\u007fid'), null);
    assert.equal(sanitizeDeepLinkWorkspaceId('a'.repeat(129)), null);
  });

  it('parses workspace query parameter from search string', () => {
    assert.equal(parseWorkspaceFromSearch('?workspace=ghorbit'), 'ghorbit');
    assert.equal(parseWorkspaceFromSearch('?foo=1&workspace=my%20repo'), 'my repo');
    assert.equal(parseWorkspaceFromSearch('?workspace=../escape'), null);
    assert.equal(parseWorkspaceFromSearch('?foo=bar'), null);
    assert.equal(parseWorkspaceFromSearch(''), null);
  });

  it('strips only workspace query parameter while preserving other params and hash', () => {
    assert.equal(
      stripWorkspaceQueryParam('https://orbit.tailnet.ts.net/app/?foo=1&workspace=ghorbit&bar=2#top'),
      '/app/?foo=1&bar=2#top'
    );
    assert.equal(
      stripWorkspaceQueryParam('https://orbit.tailnet.ts.net/?workspace=ghorbit#section'),
      '/#section'
    );
    assert.equal(
      stripWorkspaceQueryParam('https://orbit.tailnet.ts.net/?workspace=ghorbit'),
      '/'
    );
  });

  it('resolves initial workspaces with deep link precedence and fallbacks', () => {
    assert.deepEqual(
      resolveInitialWorkspaces({
        discoveredWorkspaces: ['default', 'ha', 'default', '  '],
        savedActiveId: 'default',
        deepLinkWorkspaceId: 'ha'
      }),
      { workspaceIds: ['default', 'ha'], activeWorkspaceId: 'ha' }
    );

    assert.deepEqual(
      resolveInitialWorkspaces({
        discoveredWorkspaces: ['default', 'ha'],
        savedActiveId: 'default',
        deepLinkWorkspaceId: 'ghorbit'
      }),
      { workspaceIds: ['default', 'ha', 'ghorbit'], activeWorkspaceId: 'ghorbit' }
    );

    assert.deepEqual(
      resolveInitialWorkspaces({
        discoveredWorkspaces: ['default', 'ha'],
        savedActiveId: 'ha',
        deepLinkWorkspaceId: '../escape'
      }),
      { workspaceIds: ['default', 'ha'], activeWorkspaceId: 'ha' }
    );

    assert.deepEqual(
      resolveInitialWorkspaces({
        discoveredWorkspaces: ['default', 'ha'],
        savedActiveId: 'ha',
        deepLinkWorkspaceId: null
      }),
      { workspaceIds: ['default', 'ha'], activeWorkspaceId: 'ha' }
    );

    assert.deepEqual(
      resolveInitialWorkspaces({
        discoveredWorkspaces: [],
        savedActiveId: 'missing',
        deepLinkWorkspaceId: null
      }),
      { workspaceIds: ['default'], activeWorkspaceId: 'default' }
    );
  });
});
