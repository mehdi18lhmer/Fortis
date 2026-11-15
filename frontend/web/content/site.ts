// All landing-page copy and figures live here, so components only render.
// Figures are illustrative (see legal footer). TODO: move strings to @fortis/i18n (ar/fr/en).

import { photos } from "./photos";

export const nav = [
  { href: "#accounts", label: "Accounts" },
  { href: "#cards", label: "Cards" },
  { href: "#savings", label: "Savings" },
  { href: "#transfers", label: "Transfers" },
  { href: "#plans", label: "Plans" },
] as const;

export const hero = {
  title: "Banking, built for Morocco",
  lead: "Your salary, your cards and your savings in one app. Open an account with your CIN in a few minutes, no branch visit.",
  cta: "Download the app",
  balance: 12480,
  balanceDecimals: ",50 DH",
  balanceLabel: "Personal · MAD",
};

export const salary = {
  title: "Your salary, sorted on payday",
  body: "Get paid into Fortis and split it automatically: rent set aside, bills covered, savings topped up. Spend the rest with a clear view of every dirham.",
  cta: "Switch your salary",
};

export const facts = [
  { from: 60, to: 5, unit: "min", text: "to open an account with your CIN and a selfie" },
  { from: 250, to: 0, unit: "DH", text: "monthly fee on the Essentiel plan, with a free debit card" },
  { label: "24/7", text: "in app support in Darija, French and Arabic" },
] as const;

export const savings = {
  title: "Save for what's next",
  body: "Put money aside in goal pots and earn up to 3,5% a year, credited daily.¹",
  fine: "Rate shown is for the Elite plan. Other plans earn less. Figures are illustrative.",
  cta: "Explore savings",
  rate: 0.035,
  goals: [
    { tab: "Summer trip", name: "Summer in Tangier", target: 15000, saved: 9600, by: "July", photo: photos.goalTrip },
    { tab: "Wedding", name: "Our wedding", target: 60000, saved: 21500, by: "next spring", photo: photos.goalWedding },
    { tab: "New home", name: "Deposit for a flat", target: 120000, saved: 84000, by: "December 2027", photo: photos.goalFlat },
  ],
};

export type CardMode = "physical" | "virtual";

export const cards = {
  title: "Cards that pay you back",
  body: "Earn points on every purchase and turn them into flights, cashback or donations. Freeze, unfreeze and set limits from the app.",
  fine: "Metal card available on Metal and Elite plans. Fees may apply.",
  cta: "Start earning",
  items: [
    { mode: "physical", slot: 0, style: "sand", type: "Debit", last4: "4821", label: "Essentiel", chip: true },
    { mode: "physical", slot: 1, style: "blue", type: "Debit", last4: "0937", label: "Premium", chip: true },
    { mode: "physical", slot: 2, style: "metal", type: "Metal", last4: "1150", label: "Elite", chip: true },
    { mode: "virtual", slot: 0, style: "v1", type: "Virtual", last4: "7702", label: "Online shopping", chip: false },
    { mode: "virtual", slot: 1, style: "v2", type: "Virtual", last4: "3349", label: "Subscriptions", chip: false },
    { mode: "virtual", slot: 2, style: "v3", type: "Single use", last4: "9014", label: "Regenerates", chip: false },
  ] satisfies { mode: CardMode; slot: 0 | 1 | 2; style: string; type: string; last4: string; label: string; chip: boolean }[],
};

export const assistant = {
  title: "Ask, and Fortis answers",
  body: "The Fortis assistant knows your accounts. Ask in Darija, French, Arabic or English about spending, bills or transfers, and get an answer in seconds.",
  cta: "Learn more",
};

export const security = {
  title: "Your money, kept safe",
  body: "Fortis watches every payment around the clock, stops suspicious activity before it goes through, and puts a real team behind you when something looks wrong.",
  cta: "How we protect you",
  features: [
    { icon: "lock", title: "Freeze in one tap", text: "Lost your card? Freeze it instantly and unfreeze when you find it." },
    { icon: "shield", title: "Scam alerts", text: "Risky transfers are paused and checked with you before money leaves." },
    { icon: "clock", title: "Instant notifications", text: "See every payment the second it happens, with merchant and location." },
    { icon: "face", title: "Biometric login", text: "Face ID or fingerprint on every login and every large payment." },
  ],
} as const;

export const transfers = {
  title: "Send money home, fast",
  body: "For Moroccans living abroad: send euros from your Fortis account and family in Morocco receives dirhams within minutes, at the rate you see.",
  fine: "Exchange rate below is illustrative. Live rates shown in the app.",
  rate: 10.85,
  defaultAmount: "500",
};

export type CardFinish = "navy" | "black" | "metal";

export const plansIntro = {
  title: ["Choose the plan", "that fits ", "you", "."],
  lead: "From a free account to Elite, bank the way you live.",
  cta: "Download the app",
};

export const plans: { name: string; tagline: string; price: string; text: string; finish: CardFinish; featured?: boolean }[] = [
  { name: "Essentiel", tagline: "Free and simple", price: "Free", text: "The basics, done well. A current account, a debit card and free instant transfers to other Fortis users.", finish: "navy" },
  { name: "Plus", tagline: "More freedom", price: "29 DH/month", text: "Higher limits, purchase protection on your card, and savings pots with a better rate.", finish: "navy" },
  { name: "Premium", tagline: "Travel premium", price: "69 DH/month", text: "Fee free card payments abroad, travel insurance, and priority support in the app.", finish: "black" },
  { name: "Metal", tagline: "Made of metal", price: "149 DH/month", text: "A metal card, extra points on every purchase, and free transfers to and from Europe.", finish: "metal" },
  { name: "Elite", tagline: "Ultra premium", price: "399 DH/month", text: "The best Fortis offers: top savings rate, airport lounge access, and a dedicated account manager.", finish: "black", featured: true },
];

export const footer = {
  columns: [
    [
      { title: "Personal", links: [["Current account", "#accounts"], ["Savings", "#savings"], ["Cards", "#cards"], ["Transfers abroad", "#transfers"]] },
      { title: "Help", links: [["Contact us", "#top"], ["Help centre", "#top"], ["Report fraud", "#top"]] },
    ],
    [{ title: "Plans", links: plans.map((p) => [p.name, "#plans"]) }],
    [
      { title: "Business", links: [["Business account", "#top"], ["Card acceptance", "#top"], ["Payroll", "#top"]] },
      { title: "For Moroccans abroad", links: [["Send money home", "#transfers"], ["Open from Europe", "#top"]] },
    ],
    [{ title: "Company", links: [["About Fortis", "#top"], ["Careers", "#top"], ["Press", "#top"], ["Security", "#top"]] }],
  ] as { title: string; links: [string, string][] }[][],
  social: ["Instagram", "LinkedIn", "TikTok", "X"],
  legalLinks: ["Terms", "Privacy", "Complaints", "Fees", "Cookies"],
  legal: [
    "© Fortis 2026. Fortis is a product concept. Rates, prices and figures on this page are illustrative and are not an offer.",
    "¹ Savings rates depend on your plan and are variable. Interest is calculated daily and paid monthly, and may be subject to tax.",
    "Banking services would be provided by a licensed partner bank supervised by Bank Al Maghrib.",
  ],
};
