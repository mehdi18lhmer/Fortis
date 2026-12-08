/** Inbox sections follow the device's calendar day, independently of read status. */
export function groupByNotificationDate<T>(items: readonly T[], createdAt: (item: T) => string, now = new Date()): { today: T[]; recent: T[] } {
  const today: T[] = [];
  const recent: T[] = [];
  const timestamp = (item: T) => {
    const value = Date.parse(createdAt(item));
    return Number.isFinite(value) ? value : 0;
  };
  for (const item of [...items].sort((a, b) => timestamp(b) - timestamp(a))) {
    const date = new Date(createdAt(item));
    const sameDay = date.getFullYear() === now.getFullYear()
      && date.getMonth() === now.getMonth() && date.getDate() === now.getDate();
    (sameDay ? today : recent).push(item);
  }
  return { today, recent };
}
