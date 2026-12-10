import { describe, expect, it } from "vitest";
import { parseThemePref, resolveTheme } from "../theme";

describe("appearance preference", () => {
  it("falls back to follow-system for missing or unknown values", () => {
    expect(parseThemePref(undefined)).toBe("auto");
    expect(parseThemePref("sepia")).toBe("auto");
    expect(parseThemePref("dark")).toBe("dark");
    expect(parseThemePref("light")).toBe("light");
  });

  it("follows the system only when set to follow it", () => {
    expect(resolveTheme("auto", true)).toBe("dark");
    expect(resolveTheme("auto", false)).toBe("light");
    expect(resolveTheme("light", true)).toBe("light");
    expect(resolveTheme("dark", false)).toBe("dark");
  });
});
