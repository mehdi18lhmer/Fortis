import { FortisMark } from "./FortisMark";
import styles from "./Logo.module.css";

/** Official Fortis logo: F mark + wordmark with the blue dot on the i. Inherits text colour. */
export function Logo({ href = "#top" }: { href?: string }) {
  return (
    <a className={styles.logo} href={href} aria-label="Fortis home">
      <FortisMark stem="currentColor" className={styles.mark} />
      <span className={styles.word} aria-hidden="true">
        Fort<span className={styles.i}>ı</span>s
      </span>
    </a>
  );
}
