import { forwardRef, type ButtonHTMLAttributes } from 'react';
import styles from './Button.module.css';

export type ButtonVariant = 'primary' | 'secondary' | 'danger' | 'link';
export type ButtonSize = 'sm' | 'md';

export interface ButtonProps extends ButtonHTMLAttributes<HTMLButtonElement> {
  variant?: ButtonVariant;
  /** md = 32px command control; sm = compact in-row action. */
  size?: ButtonSize;
}

/**
 * Shared button primitive. The default `type="button"` prevents accidental form
 * submissions; submit buttons pass `type="submit"` explicitly. The default
 * variant is the quiet secondary so emphasized actions stay an explicit choice.
 */
export const Button = forwardRef<HTMLButtonElement, ButtonProps>(function Button(
  { variant = 'secondary', size, className, type = 'button', ...rest },
  ref,
) {
  return (
    <button
      ref={ref}
      type={type}
      className={[styles.button, styles[variant], styles[size ?? (variant === 'link' ? 'sm' : 'md')], className]
        .filter(Boolean)
        .join(' ')}
      {...rest}
    />
  );
});
