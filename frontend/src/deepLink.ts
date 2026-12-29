/**
 * Trims and validates a deep-linked workspace ID.
 * Rejects empty strings, dot segments, path separators, ASCII control chars,
 * and IDs longer than 128 characters.
 */
export function sanitizeDeepLinkWorkspaceId(raw: string | null | undefined): string | null {
  if (raw == null) {
    return null;
  }

  const trimmed = raw.trim();
  if (trimmed.length === 0 || trimmed.length > 128) {
    return null;
  }

  if (trimmed === '.' || trimmed === '..') {
    return null;
  }

  if (trimmed.includes('/') || trimmed.includes('\\')) {
    return null;
  }

  for (let i = 0; i < trimmed.length; i += 1) {
    const code = trimmed.charCodeAt(i);
    if (code < 0x20 || code === 0x7f) {
      return null;
    }
  }

  return trimmed;
}

/**
 * Extracts and sanitizes the `workspace` query parameter from a URL search string.
 */
export function parseWorkspaceFromSearch(search: string): string | null {
  const params = new URLSearchParams(search);
  return sanitizeDeepLinkWorkspaceId(params.get('workspace'));
}

/**
 * Removes the `workspace` query parameter from a full URL while preserving
 * the pathname, remaining query parameters, and hash fragment.
 */
export function stripWorkspaceQueryParam(href: string): string {
  const url = new URL(href);
  url.searchParams.delete('workspace');
  return `${url.pathname}${url.search}${url.hash}`;
}

/**
 * Resolves the deduplicated list of initial workspace tabs and the active tab ID,
 * giving precedence to a valid deep-link workspace ID.
 */
export function resolveInitialWorkspaces(opts: {
  discoveredWorkspaces: readonly string[];
  savedActiveId: string | null;
  deepLinkWorkspaceId: string | null;
}): { workspaceIds: string[]; activeWorkspaceId: string } {
  const seen = new Set<string>();
  const workspaceIds: string[] = [];

  for (const raw of opts.discoveredWorkspaces) {
    const trimmed = raw.trim();
    if (trimmed.length > 0 && !seen.has(trimmed)) {
      seen.add(trimmed);
      workspaceIds.push(trimmed);
    }
  }

  if (workspaceIds.length === 0) {
    workspaceIds.push('default');
    seen.add('default');
  }

  const cleanDeepLink = sanitizeDeepLinkWorkspaceId(opts.deepLinkWorkspaceId);
  if (cleanDeepLink !== null) {
    if (!seen.has(cleanDeepLink)) {
      workspaceIds.push(cleanDeepLink);
    }
    return {
      workspaceIds,
      activeWorkspaceId: cleanDeepLink
    };
  }

  const activeWorkspaceId =
    opts.savedActiveId !== null && seen.has(opts.savedActiveId)
      ? opts.savedActiveId
      : workspaceIds[0];

  return {
    workspaceIds,
    activeWorkspaceId
  };
}
