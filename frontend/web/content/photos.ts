// Landing-page photography. Static imports give Next.js the real size and a blur
// placeholder, and next/image serves AVIF/WebP at the right width for each screen.

import cardsContactless from "@/assets/photos/cards-contactless.jpg";
import goalFlat from "@/assets/photos/goal-flat.jpg";
import goalTrip from "@/assets/photos/goal-trip.jpg";
import goalWedding from "@/assets/photos/goal-wedding.jpg";
import heroSky from "@/assets/photos/hero-sky.jpg";
import salaryHome from "@/assets/photos/salary-home.jpg";
import salaryPortrait from "@/assets/photos/salary-portrait.jpg";
import salaryStreet from "@/assets/photos/salary-street.jpg";
import securityCrowd from "@/assets/photos/security-crowd.jpg";

export const photos = {
  hero: { src: heroSky, alt: "Person in a blue shirt with eyes closed, face to the sun against a clear blue sky", position: "50% 16%" },
  salaryStreet: { src: salaryStreet, alt: "Man checking his phone at a café terrace", position: "62% 40%" },
  salaryPortrait: { src: salaryPortrait, alt: "Young professional in a light jacket at sunset", position: "50% 30%" },
  salaryHome: { src: salaryHome, alt: "Couple holding each other in their new home, moving boxes around them", position: "45% 45%" },
  goalTrip: { src: goalTrip, alt: "Traveller with a suitcase checking his phone at the airport", position: "40% 45%" },
  goalWedding: { src: goalWedding, alt: "Smiling woman planning on her phone at a riad café", position: "55% 35%" },
  cardsContactless: { src: cardsContactless, alt: "Hand tapping a card on a payment terminal at a café counter", position: "62% 60%" },
  securityFaceId: { src: securityCrowd, alt: "Woman in a blue coat standing calm in the middle of a rushing crowd", position: "50% 40%" },
  goalFlat: { src: goalFlat, alt: "Man looking out over the city from a high apartment at dusk", position: "45% 40%" },
} as const;
