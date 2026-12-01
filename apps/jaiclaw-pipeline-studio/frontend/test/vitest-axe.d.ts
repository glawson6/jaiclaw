// Type augmentation so jest-axe's `toHaveNoViolations` matcher type-checks under
// Vitest 5 (jest-axe ships Jest-flavoured typings only). Runtime registration
// happens in App.a11y.test.tsx via `expect.extend(toHaveNoViolations)`.
import "vitest";

declare module "vitest" {
  interface Assertion<T = any> {
    toHaveNoViolations(): T;
  }
  interface AsymmetricMatchersContaining {
    toHaveNoViolations(): unknown;
  }
}
