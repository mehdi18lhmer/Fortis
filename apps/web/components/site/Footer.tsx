import { footer } from "@/content/site";
import { Logo } from "./Logo";
import styles from "./Footer.module.css";

export function Footer() {
  return (
    <footer className={styles.footer}>
      <div className="wrap">
        <div className={styles.cols}>
          {footer.columns.map((column, i) => (
            <div key={i}>
              {column.map((group) => (
                <nav key={group.title} aria-label={group.title}>
                  <h4>{group.title}</h4>
                  <ul>
                    {group.links.map(([label, href]) => (
                      <li key={label}>
                        <a href={href}>{label}</a>
                      </li>
                    ))}
                  </ul>
                </nav>
              ))}
            </div>
          ))}
        </div>
        <div className={styles.bar}>
          <Logo />
          <div className={styles.social}>
            {footer.social.map((name) => (
              <a key={name} href="#top">
                {name}
              </a>
            ))}
          </div>
        </div>
        <div className={styles.legalLinks}>
          <span>🇲🇦 Morocco</span>
          {footer.legalLinks.map((name) => (
            <a key={name} href="#top">
              {name}
            </a>
          ))}
        </div>
        <div className={styles.legal}>
          {footer.legal.map((line) => (
            <p key={line}>{line}</p>
          ))}
        </div>
      </div>
    </footer>
  );
}
