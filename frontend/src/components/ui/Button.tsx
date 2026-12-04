import type { ButtonHTMLAttributes } from 'react'

export function Button({ className = '', ...p }: ButtonHTMLAttributes<HTMLButtonElement>) {
  return (
    <button
      {...p}
      className={`rounded-lg border border-sky-400/30 bg-gradient-to-b from-sky-500 to-sky-600 px-3.5 py-1.5 text-sm font-medium text-white shadow-[0_6px_20px_-6px_rgba(14,165,233,0.7)] transition-all duration-150 hover:from-sky-400 hover:to-sky-500 active:scale-[0.98] disabled:cursor-not-allowed disabled:opacity-40 disabled:shadow-none ${className}`}
    />
  )
}
