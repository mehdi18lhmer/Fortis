"use client";

import { useEffect, useRef } from "react";
import { security } from "@/content/site";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import { Statement } from "./Statement";
import styles from "./Security.module.css";

const ICONS: Record<(typeof security.features)[number]["icon"], React.ReactNode> = {
  lock: (
    <>
      <rect x="5" y="10" width="14" height="10" rx="2" />
      <path d="M8 10V7a4 4 0 0 1 8 0v3" />
    </>
  ),
  shield: (
    <>
      <path d="M12 3l8 3v6c0 4.5-3.4 8.3-8 9-4.6-.7-8-4.5-8-9V6z" />
      <path d="M9 12l2 2 4-4" />
    </>
  ),
  clock: (
    <>
      <circle cx="12" cy="12" r="8" />
      <path d="M12 8v4l3 2" />
    </>
  ),
  face: (
    <>
      <path d="M8 4h8a2 2 0 0 1 2 2v12a2 2 0 0 1-2 2H8a2 2 0 0 1-2-2V6a2 2 0 0 1 2-2z" />
      <circle cx="12" cy="11" r="2.5" />
      <path d="M9 16c1-1.3 5-1.3 6 0" />
    </>
  ),
};

export function Security() {
  const root = useRef<HTMLDivElement>(null);
  const video = useRef<HTMLVideoElement>(null);

  // Background video: respect reduced motion, and only play while on screen.
  useEffect(() => {
    const el = video.current;
    if (!el) return;
    if (prefersReducedMotion()) {
      el.pause();
      return;
    }
    const observer = new IntersectionObserver(([entry]) => {
      if (entry?.isIntersecting) void el.play().catch(() => {});
      else el.pause();
    });
    observer.observe(el);
    return () => observer.disconnect();
  }, []);

  useGSAP(
    () => {
      if (prefersReducedMotion()) return;
      gsap.from(`.${styles.shield}`, {
        y: 50,
        opacity: 0,
        stagger: 0.1,
        duration: 0.8,
        ease: "power3.out",
        scrollTrigger: { trigger: `.${styles.shields}`, start: "top 85%" },
      });
    },
    { scope: root },
  );

  return (
    <section ref={root} className={`band band-dark ${styles.section}`}>
      <video
        ref={video}
        className={styles.video}
        src="/videos/security-drive.mp4"
        poster="/videos/security-drive-poster.jpg"
        muted
        loop
        playsInline
        autoPlay
        preload="metadata"
        aria-hidden="true"
      />
      <div className={styles.videoShade} aria-hidden="true" />
      {/* Video fills the whole section, behind the headline and the cards */}
      <div className={styles.stage}>
        <div className="wrap">
          <Statement tone="dark" title={security.title} body={security.body} cta={{ label: security.cta, href: "#plans", variant: "white" }} />
        </div>
      </div>

      {/* Bottom: feature cards on the normal background */}
      <div className="wrap">
        <div className={styles.shields}>
          {security.features.map((f) => (
            <div key={f.title} className={styles.shield}>
              <svg viewBox="0 0 24 24" aria-hidden="true">
                {ICONS[f.icon]}
              </svg>
              <h3>{f.title}</h3>
              <p>{f.text}</p>
            </div>
          ))}
        </div>
      </div>
    </section>
  );
}
