"use client";

import Image from "next/image";
import { useRef } from "react";
import { photos } from "@/content/photos";
import { hero } from "@/content/site";
import { formatInt } from "@/lib/format";
import { clamp01, gsap, lerp, prefersReducedMotion, useGSAP } from "@/lib/gsap";
import styles from "./Hero.module.css";

/**
 * Pinned hero: the full-bleed photo clips down into an arch-shaped account card
 * (the riad doorway motif) while the balance counts up.
 */
// Arches that join the balance arch at the end of the scroll, one on each side.
const SIDE_ARCHES = [
  { side: "left", photo: photos.securityFaceId, label: "Savings · MAD", balance: 84000, chip: "Savings" },
  { side: "right", photo: photos.salaryStreet, label: "Joint · MAD", balance: 7350, chip: "Accounts" },
] as const;

export function Hero() {
  const root = useRef<HTMLElement>(null);
  const clip = useRef<HTMLDivElement>(null);
  const scene = useRef<HTMLDivElement>(null);
  const shadeCopy = useRef<HTMLDivElement>(null);
  const shadeBalance = useRef<HTMLDivElement>(null);
  const copy = useRef<HTMLDivElement>(null);
  const frame = useRef<HTMLDivElement>(null);
  const balance = useRef<HTMLDivElement>(null);
  const sideArches = useRef<(HTMLDivElement | null)[]>([]);
  const amount = useRef<HTMLSpanElement>(null);

  useGSAP(
    () => {
      const heroEl = root.current;
      const clipEl = clip.current;
      const sceneEl = scene.current;
      const photoBoxEl = sceneEl?.querySelector<HTMLElement>(`.${styles.photoBox}`) ?? null;
      const shadeCopyEl = shadeCopy.current;
      const shadeBalEl = shadeBalance.current;
      const copyEl = copy.current;
      const frameEl = frame.current;
      const balEl = balance.current;
      const sides = sideArches.current.flatMap((el, i) => {
        const info = el?.querySelector<HTMLElement>("[data-info]");
        const amount = el?.querySelector<HTMLElement>("[data-amount]");
        const photo = el?.firstElementChild as HTMLElement | null | undefined;
        return el && info && amount && photo
          ? [{ el, info, amount, photo, img: el.querySelector<HTMLElement>("img"), cfg: SIDE_ARCHES[i]! }]
          : [];
      });
      const amtEl = amount.current;
      if (prefersReducedMotion() || !heroEl || !clipEl || !sceneEl || !photoBoxEl || !shadeCopyEl || !shadeBalEl || !copyEl || !frameEl || !balEl || !amtEl) return;

      let g = { vh: 0, W: 0, H: 0, top: 0, side: 0, bottom: 0, R: 0, dx: 0 };
      const measure = () => {
        const vw = heroEl.clientWidth;
        const vh = heroEl.clientHeight;
        const W = Math.min(380, vw * 0.82);
        const H = Math.min(520, vh * 0.72);
        const top = Math.max(84, (vh - H) / 2 + 24);
        const side = (vw - W) / 2;
        // The woman sits right of centre; slide her back to the middle as the photo fills the arch.
        // offsetLeft ignores the CSS translate, so this reads the box's resting position.
        const dx = vw / 2 - photoBoxEl.offsetLeft;
        g = { vh, W, H, top, side, bottom: Math.max(0, vh - top - H), R: W / 2, dx };
        const frameBox = { left: `${side}px`, top: `${top}px`, width: `${W}px`, height: `${H}px` };
        Object.assign(frameEl.style, frameBox, { borderRadius: `${W / 2}px ${W / 2}px 24px 24px` });
        Object.assign(balEl.style, frameBox);
        // Side arches: beside the balance arch, bottom-aligned. Full size when there is room,
        // smaller on narrower windows, hidden on phones.
        const gap = Math.max(24, W * 0.1);
        const sideW = Math.min(W, side - gap - 16);
        const sideH = sideW * (H / W);
        for (const s of sides) {
          Object.assign(s.el.style, {
            left: `${s.cfg.side === "left" ? side - gap - sideW : side + W + gap}px`,
            top: `${top + H - sideH}px`,
            width: `${sideW}px`,
            height: `${sideH}px`,
            display: sideW >= 170 ? "block" : "none",
          });
          s.photo.style.borderRadius = `${sideW / 2}px ${sideW / 2}px 24px 24px`;
        }
      };

      const ease = gsap.parseEase("power2.inOut");
      const render = (p: number) => {
        const t = ease(clamp01(p / 0.75));
        const { side, top, bottom, R } = g;
        clipEl.style.clipPath = `inset(${top * t}px ${side * t}px ${bottom * t}px ${side * t}px round ${R * t}px ${R * t}px ${24 * t}px ${24 * t}px)`;
        sceneEl.style.transform = `scale(${lerp(1.04, 1, t)})`;
        photoBoxEl.style.transform = `translateX(${g.dx * t}px)`;
        const c = clamp01(p / 0.32);
        copyEl.style.opacity = String(1 - c);
        copyEl.style.transform = `translateY(${-70 * c}px)`;
        copyEl.style.visibility = c >= 1 ? "hidden" : "visible";
        shadeCopyEl.style.opacity = String(1 - c);
        frameEl.style.opacity = String(clamp01((p - 0.55) / 0.25));
        const o = clamp01((p - 0.6) / 0.3);
        balEl.style.opacity = String(o);
        shadeBalEl.style.opacity = String(o);
        balEl.style.transform = `translateY(${(1 - o) * 24}px)`;
        amtEl.textContent = formatInt(lerp(0, hero.balance, ease(o)));
        // Side arches slide in from the outside edges, photos settle from a zoom like the hero,
        // then their numbers rise and count up on the same timing as the balance.
        // Only after the photo has finished shrinking into the arch (t reaches 1 at p = 0.75).
        const so = clamp01((p - 0.74) / 0.2);
        for (const s of sides) {
          // Start further out and move inward to rest, so they never overlap the middle arch.
          const dir = s.cfg.side === "left" ? -1 : 1;
          s.el.style.opacity = String(so);
          s.el.style.transform = `translateX(${dir * (1 - ease(so)) * 60}px)`;
          if (s.img) s.img.style.transform = `scale(${lerp(1.18, 1, ease(so))})`;
          s.info.style.opacity = String(o);
          s.info.style.transform = `translateY(${(1 - o) * 24}px)`;
          s.amount.textContent = formatInt(lerp(0, s.cfg.balance, ease(o)));
        }
      };

      measure();
      render(0);
      const state = { p: 0 };
      gsap.to(state, {
        p: 1,
        ease: "none",
        onUpdate: () => render(state.p),
        scrollTrigger: {
          trigger: heroEl,
          start: "top top",
          end: "+=130%",
          pin: true,
          scrub: 0.6,
          anticipatePin: 1,
          onRefreshInit: measure,
          onRefresh: () => render(state.p),
        },
      });
    },
    { scope: root },
  );

  return (
    <section ref={root} className={styles.hero} aria-labelledby="hero-title">
      <div ref={clip} className={styles.clip}>
        <div ref={scene} className={styles.scene}>
          <div className={styles.photoBox}>
            <Image
              src={photos.hero.src}
              alt={photos.hero.alt}
              fill
              priority
              quality={85}
              sizes="(max-width: 900px) 100vw, (max-aspect-ratio: 13/10) 100vw, 75vh"
              placeholder="blur"
              className={styles.photo}
            />
          </div>
          <div ref={shadeCopy} className={styles.shadeCopy} aria-hidden="true" />
          <div ref={shadeBalance} className={styles.shadeBalance} aria-hidden="true" />
        </div>
      </div>
      <div ref={frame} className={styles.frame} aria-hidden="true" />
      <div ref={copy} className={`wrap ${styles.copy}`}>
        <h1 id="hero-title" className={styles.title}>
          {hero.title}
        </h1>
        <p className={styles.lead}>{hero.lead}</p>
        <div className={styles.cta}>
          <a className="btn btn-ink" href="#plans">
            {hero.cta}
          </a>
        </div>
      </div>
      <div ref={balance} className={styles.balance} aria-hidden="true">
        <small>{hero.balanceLabel}</small>
        <div className={`${styles.amount} num`}>
          <span ref={amount}>{formatInt(hero.balance)}</span>
          <span className={styles.dec}>{hero.balanceDecimals}</span>
        </div>
        <span className="chip">Accounts</span>
      </div>
      {SIDE_ARCHES.map((arch, i) => (
        <div
          key={arch.side}
          ref={(el) => {
            sideArches.current[i] = el;
          }}
          className={styles.side}
          aria-hidden="true"
        >
          <div className={styles.sidePhoto}>
            <Image
              src={arch.photo.src}
              alt=""
              fill
              quality={85}
              sizes="380px"
              placeholder="blur"
              style={{ objectFit: "cover", objectPosition: arch.photo.position }}
            />
          </div>
          <div data-info className={styles.sideInfo}>
            <small>{arch.label}</small>
            <div className={`${styles.amount} ${styles.sideAmount} num`}>
              <span data-amount>{formatInt(arch.balance)}</span>
              <span className={styles.dec}>,00 DH</span>
            </div>
            <span className="chip">{arch.chip}</span>
          </div>
        </div>
      ))}
    </section>
  );
}
