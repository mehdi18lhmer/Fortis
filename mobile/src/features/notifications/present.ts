// How the Alerts screen presents a server notification. Pure, so it is tested without React Native.
import type { IconName } from "../../components/Icon";
import type { ApiNotification } from "./api";

/**
 * Only renewal and trial reminders are rebuilt from the subscription (localized date and amount). Every other
 * type (possible overlap, price change, …) shows the title and text the server stored: before this, any notice
 * linked to a subscription was shown as "X renews in N days", which was wrong for them.
 */
export function usesRenewalCopy(type: ApiNotification["type"]): boolean {
  return type === "RENEWAL" || type === "TRIAL";
}

export function notificationIcon(type: ApiNotification["type"]): IconName {
  switch (type) {
    case "RENEWAL":
    case "TRIAL":
      return "calendar";
    case "POTENTIAL_DUPLICATE":
      return "copy";
    case "PRICE_CHANGE":
      return "wallet";
    case "DISCOVERY_REVIEW":
      return "search";
    default:
      return "bell";
  }
}
