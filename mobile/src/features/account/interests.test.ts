import { describe, expect, it } from "vitest";
import { INTEREST_ICONS, INTERESTS, toggleInterest, type Interest } from "./interests";

describe("toggleInterest", () => {
  it("adds a category that was not picked", () => {
    expect(toggleInterest([], "music")).toEqual(["music"]);
  });

  it("removes a category that was picked", () => {
    expect(toggleInterest(["streaming", "music"], "streaming")).toEqual(["music"]);
  });

  it("keeps the screen order whatever order they were tapped in", () => {
    let picked: Interest[] = [];
    for (const key of ["software", "streaming", "design"] as const) picked = toggleInterest(picked, key);
    expect(picked).toEqual(["streaming", "design", "software"]);
  });

  it("drops duplicates and unknown keys", () => {
    const messy = ["music", "music", "nope"] as unknown as Interest[];
    expect(toggleInterest(messy, "news")).toEqual(["music", "news"]);
  });

  it("does not change the list it was given", () => {
    const picked: Interest[] = ["music"];
    toggleInterest(picked, "news");
    expect(picked).toEqual(["music"]);
  });
});

describe("INTEREST_ICONS", () => {
  it("has an icon for every category", () => {
    for (const key of INTERESTS) expect(INTEREST_ICONS[key]).toBeTruthy();
  });
});
