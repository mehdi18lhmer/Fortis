(() => {
  const body = document.body;
  const header = document.querySelector(".site-header");
  const toggle = document.querySelector(".menu-toggle");
  const nav = document.querySelector(".primary-nav");
  body.classList.add("js-ready");

  const closeMenu = () => {
    header.classList.remove("menu-open");
    toggle.setAttribute("aria-expanded", "false");
    toggle.setAttribute("aria-label", "Ouvrir le menu");
  };

  toggle.addEventListener("click", () => {
    const isOpen = header.classList.toggle("menu-open");
    toggle.setAttribute("aria-expanded", String(isOpen));
    toggle.setAttribute("aria-label", isOpen ? "Fermer le menu" : "Ouvrir le menu");
  });

  nav.querySelectorAll("a").forEach((link) => {
    link.addEventListener("click", closeMenu);
  });

  document.addEventListener("keydown", (event) => {
    if (event.key === "Escape") closeMenu();
  });

  document.querySelectorAll(".tabs-shell").forEach((shell) => {
    const buttons = shell.querySelectorAll(".tab-btn");
    const panels = shell.querySelectorAll(".tab-panel");
    buttons.forEach((btn) => {
      btn.addEventListener("click", () => {
        if (btn.classList.contains("is-active")) return;
        buttons.forEach((b) => {
          b.classList.toggle("is-active", b === btn);
          b.setAttribute("aria-selected", String(b === btn));
        });
        panels.forEach((panel) => {
          panel.classList.toggle("is-active", panel.dataset.panel === btn.dataset.tab);
        });
      });
    });
  });

  let scrollTick = false;
  const updateScroll = () => {
    const max = document.documentElement.scrollHeight - window.innerHeight;
    const progress = max > 0 ? (window.scrollY / max) * 100 : 0;
    document.querySelector(".scroll-progress").style.width = progress + "%";
    header.classList.toggle("is-scrolled", window.scrollY > 24);
    scrollTick = false;
  };
  window.addEventListener("scroll", () => {
    if (!scrollTick) {
      window.requestAnimationFrame(updateScroll);
      scrollTick = true;
    }
  }, { passive: true });
  updateScroll();

  if (!window.gsap || !window.ScrollTrigger) return;

  gsap.registerPlugin(ScrollTrigger);
  const motion = gsap.matchMedia();
  motion.add("(prefers-reduced-motion: no-preference)", () => {
    const intro = gsap.timeline({ defaults: { ease: "power3.out" } });
    intro
      .from(".hero-copy .eyebrow", { y: 16, autoAlpha: 0, duration: .6 })
      .from(".hero h1 > span", { yPercent: 110, autoAlpha: 0, duration: .9, stagger: .13 }, "-=.25")
      .from(".hero-description", { y: 18, autoAlpha: 0, duration: .65 }, "-=.5")
      .from(".hero-actions > *", { y: 14, autoAlpha: 0, duration: .55, stagger: .1 }, "-=.36")
      .from(".hero-phone-frame", { y: 50, autoAlpha: 0, duration: 1, ease: "power3.out" }, "-=.6");

    gsap.utils.toArray(".floating-chip").forEach((chip, i) => {
      gsap.to(chip, {
        y: -8,
        duration: 3.4,
        ease: "sine.inOut",
        yoyo: true,
        repeat: -1,
        delay: i * .3
      });
    });

    gsap.utils.toArray(".reveal").forEach((element) => {
      gsap.from(element, {
        y: 32,
        autoAlpha: 0,
        duration: .8,
        ease: "power2.out",
        scrollTrigger: {
          trigger: element,
          start: "top 87%",
          once: true
        }
      });
    });

    gsap.to(".hero-bg", {
      scale: 1.08,
      ease: "none",
      scrollTrigger: {
        trigger: ".hero",
        start: "top top",
        end: "bottom top",
        scrub: .8
      }
    });

    gsap.to(".card-art-glow", {
      scale: 1.18,
      ease: "none",
      scrollTrigger: {
        trigger: ".story-card-section",
        start: "top bottom",
        end: "bottom top",
        scrub: 1
      }
    });

    gsap.from(".pricing-card", {
      y: 34,
      autoAlpha: 0,
      duration: .65,
      stagger: .1,
      ease: "power2.out",
      scrollTrigger: {
        trigger: ".pricing-grid",
        start: "top 85%",
        once: true
      }
    });

    gsap.from(".principle-card", {
      y: 34,
      autoAlpha: 0,
      duration: .65,
      stagger: .13,
      ease: "power2.out",
      scrollTrigger: {
        trigger: ".principles-grid",
        start: "top 83%",
        once: true
      }
    });

    gsap.from(".closing-pattern span", {
      yPercent: 16,
      stagger: .12,
      ease: "none",
      scrollTrigger: {
        trigger: ".closing-section",
        start: "top bottom",
        end: "bottom top",
        scrub: 1
      }
    });
  });
})();
