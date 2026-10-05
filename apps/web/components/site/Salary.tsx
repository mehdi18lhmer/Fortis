"use client";

import Image from "next/image";
import { useRef } from "react";
import { photos } from "@/content/photos";
import { salary } from "@/content/site";
import { gsap, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import { Statement } from "./Statement";
import styles from "./Salary.module.css";

type Photo = (typeof photos)[keyof typeof photos];

function SceneMedia({ photo }: { photo: Photo }) {
  return (
    <div className={styles.media}>
      <Image
        src={photo.src}
        alt={photo.alt}
        fill
        quality={85}
        sizes="(max-width: 720px) 72vw, 320px"
        placeholder="blur"
        style={{ objectFit: "cover", objectPosition: photo.position }}
      />
    </div>
  );
}

export function Salary() {
  const trio = useRef<HTMLDivElement>(null);

  // Side cards slide out from behind the centre one (desktop); simple rise on mobile.
  useGSAP(
    () => {
      if (prefersReducedMotion() || !trio.current) return;
      const scenes = gsap.utils.toArray<HTMLElement>(`.${styles.scene}`, trio.current);
      const [left, centre, right] = scenes;
      const mm = gsap.matchMedia();
      mm.add("(min-width: 721px)", () => {
        gsap
          .timeline({ scrollTrigger: { trigger: trio.current, start: "top 95%", end: "top 40%", scrub: 0.6 } })
          .from(centre!, { scale: 0.86, y: 70 }, 0)
          .from(left!, { xPercent: 85, rotate: -8, opacity: 0, scale: 0.9 }, 0)
          .from(right!, { xPercent: -85, rotate: 8, opacity: 0, scale: 0.9 }, 0)
          .from(gsap.utils.toArray(`.${styles.overlay}`, trio.current), { y: 40, opacity: 0, stagger: 0.08 }, 0.35);
      });
      mm.add("(max-width: 720px)", () => {
        gsap.from(scenes, {
          y: 60,
          opacity: 0,
          stagger: 0.1,
          duration: 0.8,
          ease: "power3.out",
          scrollTrigger: { trigger: trio.current, start: "top 85%" },
        });
      });
    },
    { scope: trio },
  );

  return (
    <section className="band band-light" id="accounts">
      <div className="wrap">
        <Statement tone="light" title={salary.title} body={salary.body} cta={{ label: salary.cta, href: "#plans", variant: "dark" }} />
        <div ref={trio} className={styles.trio}>
          <div className={`${styles.scene} ${styles.tea}`}>
            <SceneMedia photo={photos.salaryStreet} />
            <small>Personal · MAD</small>
            <div className={`${styles.amt} num`}>3 126 DH</div>
            <span className="chip">Accounts</span>
            <div className={`${styles.overlay} ${styles.toast}`}>
              <span className={styles.ic} aria-hidden="true">☕</span>
              <div>
                <b>Café des Épices</b>
                <em>Yesterday, 09:02</em>
              </div>
              <span className={`${styles.v} num`}>−28,00</span>
            </div>
          </div>
          <div className={`${styles.scene} ${styles.blue}`}>
            <SceneMedia photo={photos.salaryPortrait} />
            <small>Personal</small>
            <div className={`${styles.amt} num`}>12 480 DH</div>
            <span className="chip">Accounts</span>
            <div className={`${styles.overlay} ${styles.badges}`}>
              <span>
                Salary switch
                <br />
                in one tap
              </span>
              <span>
                Instant
                <br />
                transfers
              </span>
            </div>
          </div>
          <div className={`${styles.scene} ${styles.garden}`}>
            <SceneMedia photo={photos.salaryHome} />
            <small>Joint · MAD</small>
            <div className={`${styles.amt} num`}>7 350 DH</div>
            <span className="chip">Accounts</span>
            <div className={`${styles.overlay} ${styles.toast}`}>
              <span className={styles.ic} aria-hidden="true">⌂</span>
              <div>
                <b>Rent, Guéliz</b>
                <em>Due today</em>
              </div>
              <span className={`${styles.v} num`}>−4 500</span>
            </div>
          </div>
        </div>
      </div>
    </section>
  );
}
