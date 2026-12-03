// Synthetic data only. Nothing here is a backend memory or authorization record.
export function fixtureMemories() {
  return [
    { id: "sample-1", revision: 1, text: "The sample user prefers concise explanations." },
    { id: "sample-2", revision: 1, text: "The sample user enjoys learning about space." },
  ];
}

export function updateMemoryPreview({ items }, command) {
  const item = items.find(candidate => candidate.id === command.id);
  if (!item || item.revision !== command.revision) {
    return { items, error: "This sample has changed. Review the current list." };
  }
  if (command.type === "delete") {
    return { items: items.filter(candidate => candidate !== item), notice: "Sample memory deleted in this preview." };
  }
  if (command.type !== "edit" || typeof command.text !== "string" ||
      !command.text.trim() || /[\p{Cc}\p{Cf}\p{Cs}]/u.test(command.text) ||
      new TextEncoder().encode(command.text).length > 512) {
    return { items, error: "Enter a nonempty sample of at most 512 UTF-8 bytes without control characters." };
  }
  if (command.text === item.text) return { items, notice: "No change to the sample memory." };
  return { items: items.map(candidate => candidate === item ?
    { ...item, revision: item.revision + 1, text: command.text } : candidate),
    notice: "Sample memory updated in this preview." };
}
