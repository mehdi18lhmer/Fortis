import type { CardFinish } from "@/content/site";
import { FortisMark } from "./FortisMark";
import styles from "./CardArt.module.css";

/** A Fortis payment card drawn in CSS: navy, black or metal finish, with the arch motif. */
export function CardArt({ finish, className = "" }: { finish: CardFinish; className?: string }) {
  return (
    <div className={`${styles.card} ${styles[finish]} ${className}`} aria-hidden="true">
      <span className={styles.arch} />
      <span className={styles.brand}>
        <FortisMark stem={finish === "metal" ? "#1d1e23" : "#ffffff"} className={styles.brandMark} />
        Fortis
      </span>
      <span className={styles.chip} />
      <svg className={styles.wave} viewBox="0 0 24 24">
        <path d="M8 7.5a6.5 6.5 0 0 1 0 9M11.5 5a10 10 0 0 1 0 14M15 2.5a13.5 13.5 0 0 1 0 19" />
      </svg>
      <span className={styles.tier}>{finish === "metal" ? "METAL" : "DEBIT"}</span>
    </div>
  );
}
