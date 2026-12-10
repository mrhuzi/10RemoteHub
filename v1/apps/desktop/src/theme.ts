import { useSyncExternalStore } from "react";

/** 外观：跟随系统 / 浅色 / 深色. Stored in `settings.theme` (shared with the HUD window) and mirrored
 *  to localStorage so the next launch paints the right colours before the library loads. */
export type ThemePref = "auto" | "light" | "dark";
export type ResolvedTheme = "light" | "dark";

const STORAGE_KEY = "remotehub.theme";
const DARK_QUERY = "(prefers-color-scheme: dark)";

export function parseThemePref(raw: unknown): ThemePref {
  return raw === "light" || raw === "dark" ? raw : "auto";
}

function systemPrefersDark(): boolean {
  if (typeof window === "undefined") return false;
  try {
    return Boolean(window.matchMedia?.(DARK_QUERY).matches);
  } catch {
    return false;
  }
}

export function resolveTheme(pref: ThemePref, systemDark: boolean = systemPrefersDark()): ResolvedTheme {
  if (pref === "auto") return systemDark ? "dark" : "light";
  return pref;
}

function readStoredPref(): ThemePref {
  if (typeof window === "undefined") return "auto";
  try {
    return parseThemePref(window.localStorage?.getItem(STORAGE_KEY));
  } catch {
    return "auto";
  }
}

let currentPref: ThemePref = readStoredPref();
let currentTheme: ResolvedTheme = resolveTheme(currentPref);
const listeners = new Set<() => void>();

function applyDomTheme(theme: ResolvedTheme): void {
  if (typeof document !== "undefined" && document.documentElement) {
    document.documentElement.dataset.theme = theme;
  }
}

/** Native title bar / window chrome follows the same choice (`null` = follow the OS). */
function applyWindowTheme(pref: ThemePref): void {
  if (typeof window === "undefined" || !("__TAURI_INTERNALS__" in window)) return;
  void import("@tauri-apps/api/window")
    .then(({ getCurrentWindow }) => getCurrentWindow().setTheme(pref === "auto" ? null : pref))
    .catch(() => undefined);
}

applyDomTheme(currentTheme);

export function getThemePref(): ThemePref {
  return currentPref;
}

export function getTheme(): ResolvedTheme {
  return currentTheme;
}

export function setThemePref(pref: ThemePref, options?: { persistStorage?: boolean }): ResolvedTheme {
  const normalized = parseThemePref(pref);
  const next = resolveTheme(normalized);
  const changed = normalized !== currentPref || next !== currentTheme;
  const prefChanged = normalized !== currentPref;
  currentPref = normalized;
  currentTheme = next;
  applyDomTheme(next);
  if (prefChanged) applyWindowTheme(normalized);
  if (options?.persistStorage !== false && typeof window !== "undefined") {
    try {
      window.localStorage?.setItem(STORAGE_KEY, normalized);
    } catch {
      // Ignore storage access errors in restricted webviews.
    }
  }
  if (changed) for (const fn of listeners) fn();
  return next;
}

export function initThemeFromSettings(settings?: Record<string, unknown>): ResolvedTheme {
  return setThemePref(parseThemePref(settings?.theme));
}

function subscribeTheme(listener: () => void): () => void {
  listeners.add(listener);
  return () => {
    listeners.delete(listener);
  };
}

if (typeof window !== "undefined") {
  // A pinned choice set on the previous run also has to reach the native window chrome.
  if (currentPref !== "auto") applyWindowTheme(currentPref);
  try {
    window.matchMedia?.(DARK_QUERY).addEventListener("change", () => {
      if (currentPref === "auto") setThemePref("auto", { persistStorage: false });
    });
  } catch {
    // Older webviews without matchMedia listeners keep the theme from launch.
  }
}

/** React hook: current preference and the colours actually in use. */
export function useTheme() {
  const snapshot = useSyncExternalStore(
    subscribeTheme,
    () => `${currentPref}|${currentTheme}`,
    () => "auto|light"
  );
  const [pref, theme] = snapshot.split("|") as [ThemePref, ResolvedTheme];
  return { pref, theme, isDark: theme === "dark", setThemePref };
}
