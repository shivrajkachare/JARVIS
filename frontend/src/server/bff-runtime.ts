import { createBff } from "./bff";

// Activation requires accepted Identity endpoints, provisioned mTLS and a durable store.
export const bff = createBff();
