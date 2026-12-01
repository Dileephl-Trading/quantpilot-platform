import { DestroyRef, inject, signal } from '@angular/core';

export const SUCCESS_MS = 2500;
export const ERROR_MS = 5000;

export function timedFeedback<T>(empty: T, duration: number) {
  const state = signal(empty);
  let timer: ReturnType<typeof setTimeout> | undefined;
  let destroyed = false;
  inject(DestroyRef).onDestroy(() => {
    destroyed = true;
    clearTimeout(timer);
  });

  return Object.assign(state.asReadonly(), {
    set(value: T) {
      if (destroyed) return;
      clearTimeout(timer);
      state.set(value);
      if (!Object.is(value, empty)) timer = setTimeout(() => state.set(empty), duration);
    }
  });
}
