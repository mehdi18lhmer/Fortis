// Official Fortis "F" mark: navy stem with a leaf-shaped top bar, and a blue leaf in the middle.
// `stem` defaults to the brand navy; pass "currentColor" (or white) on dark backgrounds.
export function FortisMark({ stem = "#0b1f4f", leaf = "#1f63f0", className }: { stem?: string; leaf?: string; className?: string }) {
  return (
    <svg className={className} viewBox="0 0 100 120" aria-hidden="true" focusable="false">
      <path d="M0 120V30C0 13.4 13.4 0 30 0h70c0 21-15.5 36-36 36H33v84z" fill={stem} />
      <path d="M33 54h64c0 20-14 34-34 34H33z" fill={leaf} />
    </svg>
  );
}
