'use client';

import { useState } from 'react';
import type { ClipboardEvent, DragEvent } from 'react';

/** Files carried by a paste event. Only image/* items are considered. */
export function extractClipboardImages(data: DataTransfer | null): File[] {
  if (!data) return [];
  const files: File[] = [];
  if (data.items && data.items.length) {
    for (const item of Array.from(data.items)) {
      if (item.kind === 'file' && item.type.toLowerCase().startsWith('image/')) {
        const file = item.getAsFile();
        if (file) files.push(file);
      }
    }
  }
  if (files.length === 0 && data.files && data.files.length) {
    for (const file of Array.from(data.files)) {
      if (file.type.toLowerCase().startsWith('image/')) files.push(file);
    }
  }
  return files;
}

/** Image files from a drop event (accepts images without a MIME type by extension). */
export function extractDroppedImages(data: DataTransfer | null): File[] {
  if (!data) return [];
  const files: File[] = [];
  for (const file of Array.from(data.files || [])) {
    if (file.type.toLowerCase().startsWith('image/') || /\.(jpe?g|png|webp)$/i.test(file.name)) files.push(file);
  }
  if (files.length === 0 && data.items && data.items.length) {
    for (const item of Array.from(data.items)) {
      if (item.kind === 'file' && item.type.toLowerCase().startsWith('image/')) {
        const file = item.getAsFile();
        if (file) files.push(file);
      }
    }
  }
  return files;
}

function hasFiles(data: DataTransfer | null): boolean {
  return Boolean(data && Array.from(data.types || []).includes('Files'));
}

/**
 * Handlers for one focused image-import zone.
 * Paste is only intercepted when the event actually carries image files, and the
 * listener lives on the zone itself, so text inputs elsewhere keep native paste.
 */
export function useImagePasteZone(onFiles: (files: File[]) => void, disabled = false) {
  const [dragging, setDragging] = useState(false);

  function onPaste(e: ClipboardEvent<HTMLElement>) {
    if (disabled) return;
    const files = extractClipboardImages(e.clipboardData);
    if (!files.length) return;
    e.preventDefault();
    onFiles(files);
  }

  function onDragEnter(e: DragEvent<HTMLElement>) {
    if (disabled || !hasFiles(e.dataTransfer)) return;
    e.preventDefault();
    setDragging(true);
  }

  function onDragOver(e: DragEvent<HTMLElement>) {
    if (disabled || !hasFiles(e.dataTransfer)) return;
    e.preventDefault();
    e.dataTransfer.dropEffect = 'copy';
  }

  function onDragLeave(e: DragEvent<HTMLElement>) {
    if (e.currentTarget.contains(e.relatedTarget as Node | null)) return;
    setDragging(false);
  }

  function onDrop(e: DragEvent<HTMLElement>) {
    if (disabled) return;
    if (!hasFiles(e.dataTransfer)) {
      setDragging(false);
      return;
    }
    e.preventDefault();
    setDragging(false);
    const files = extractDroppedImages(e.dataTransfer);
    if (files.length) onFiles(files);
  }

  return {
    dragging,
    handlers: { onPaste, onDragEnter, onDragOver, onDragLeave, onDrop },
  };
}
