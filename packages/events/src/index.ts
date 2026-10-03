// Event Bus — ARCHITECTURE.md §7.
// Async events only, not every synchronous user action.

export const Topics = {
  CustomerCreated: "customer.created",
  KycVerified: "kyc.verified",
  AccountUpdated: "account.updated",
  TransferCompleted: "transfer.completed",
  CardFrozen: "card.frozen",
  TransactionCreated: "transaction.created",
  FraudAlert: "fraud.alert",
  NotificationRequested: "notification.requested",
} as const;

export type Topic = (typeof Topics)[keyof typeof Topics];

export interface FortisEvent<T = unknown> {
  id: string;
  topic: Topic;
  occurredAt: string;
  producer: string;
  payload: T;
}

export type EventHandler<T = unknown> = (event: FortisEvent<T>) => Promise<void>;

/** Implemented in-memory for dev and by Kafka in production. */
export interface EventBus {
  publish<T>(topic: Topic, payload: T, producer: string): Promise<void>;
  subscribe<T>(topic: Topic, handler: EventHandler<T>): void;
}

export function createInMemoryEventBus(): EventBus {
  const handlers = new Map<Topic, EventHandler<any>[]>();
  return {
    async publish(topic, payload, producer) {
      const event: FortisEvent = {
        id: crypto.randomUUID(),
        topic,
        occurredAt: new Date().toISOString(),
        producer,
        payload,
      };
      await Promise.all((handlers.get(topic) ?? []).map((h) => h(event)));
    },
    subscribe(topic, handler) {
      handlers.set(topic, [...(handlers.get(topic) ?? []), handler]);
    },
  };
}
