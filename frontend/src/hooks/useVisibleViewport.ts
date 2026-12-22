import { useEffect } from "react";

/**
 * iOS Safari slides the keyboard over the page without resizing it, so a bottom sheet ends up behind it.
 * Publishes the part that is still visible as --vv-top / --vv-height for .sheet-viewport (index.css).
 */
export function useVisibleViewport() {
  useEffect(() => {
    const viewport = window.visualViewport;
    if (!viewport) return;
    const { style } = document.documentElement;
    function update() {
      const hidden = document.documentElement.clientHeight - viewport!.height;
      // Pinch zoom shrinks the visual viewport too, and toolbars move it by less than a keyboard does.
      if (viewport!.scale < 1.05 && hidden > 120) {
        style.setProperty("--vv-top", `${viewport!.offsetTop}px`);
        style.setProperty("--vv-height", `${viewport!.height}px`);
      } else {
        clear();
      }
    }
    function clear() {
      style.removeProperty("--vv-top");
      style.removeProperty("--vv-height");
    }
    viewport.addEventListener("resize", update);
    viewport.addEventListener("scroll", update);
    return () => {
      viewport.removeEventListener("resize", update);
      viewport.removeEventListener("scroll", update);
      clear();
    };
  }, []);
}
