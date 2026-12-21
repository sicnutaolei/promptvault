'use client';

import type { ReactNode } from 'react';
import { useImagePasteZone } from './useClipboardImages';

/**
 * Focusable container that accepts Ctrl+V paste and image drag-and-drop.
 * Click/tap it first so the paste event targets the zone; text fields outside
 * the zone never have their paste intercepted.
 */
export default function ImageImportZone({
  onFiles,
  disabled = false,
  className = '',
  children,
}: {
  onFiles: (files: File[]) => void;
  disabled?: boolean;
  className?: string;
  children: ReactNode;
}) {
  const { dragging, handlers } = useImagePasteZone(onFiles, disabled);
  return (
    <div
      tabIndex={0}
      role="group"
      aria-label="图片导入区域：点击后可粘贴图片"
      {...handlers}
      className={`rounded-xl border p-3 outline-none transition focus:border-[#a9c6ea] focus-visible:ring-2 focus-visible:ring-[#4f86d6]/15 ${
        dragging ? 'border-[#4f86d6] bg-[#f5f9ff]' : 'border-[#ebeff5]'
      } ${className}`}
    >
      {children}
    </div>
  );
}
