import { Assistant } from "@/components/site/Assistant";
import { Cards } from "@/components/site/Cards";
import { Footer } from "@/components/site/Footer";
import { Header } from "@/components/site/Header";
import { Hero } from "@/components/site/Hero";
import { Plans } from "@/components/site/Plans";
import { Salary } from "@/components/site/Salary";
import { Savings } from "@/components/site/Savings";
import { ScrollRefresh } from "@/components/site/ScrollRefresh";
import { Security } from "@/components/site/Security";
import { Transfers } from "@/components/site/Transfers";
import { Trust } from "@/components/site/Trust";

// Public landing page — ARCHITECTURE.md §4.2. Section order matters: pinned
// sections (Hero, Cards) must be created top to bottom for ScrollTrigger.
export default function Home() {
  return (
    <>
      <a className="skip-link" href="#main">
        Skip to content
      </a>
      <Header />
      <main id="main">
        <span id="top" />
        <Hero />
        <Salary />
        <Trust />
        <Savings />
        <Cards />
        <Assistant />
        <Security />
        <Transfers />
        <Plans />
      </main>
      <Footer />
      <ScrollRefresh />
    </>
  );
}
