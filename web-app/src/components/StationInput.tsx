import { useEffect, useId, useRef, useState } from "react";
import { api } from "../lib/api";
import type { Station } from "../lib/types";

/** Accessible station autocomplete (combobox): type a city, name or code; arrow keys + Enter to pick. */
export function StationInput({ label, value, onChange }: { label: string; value: Station | null; onChange: (s: Station | null) => void }) {
  const [text, setText] = useState(value ? `${value.name} (${value.code})` : "");
  const [options, setOptions] = useState<Station[]>([]);
  const [open, setOpen] = useState(false);
  const [active, setActive] = useState(0);
  const id = useId();
  const timer = useRef<number>();
  const latest = useRef(0); // drop replies to older keystrokes that arrive after newer ones

  useEffect(() => setText(value ? `${value.name} (${value.code})` : ""), [value]);

  const search = (q: string) => {
    window.clearTimeout(timer.current);
    timer.current = window.setTimeout(async () => {
      const seq = ++latest.current;
      try {
        const found = await api<Station[]>(`/api/stations?q=${encodeURIComponent(q)}`);
        if (seq !== latest.current) return;
        setOptions(found);
        setActive(0);
        setOpen(true);
      } catch {
        if (seq === latest.current) setOptions([]);
      }
    }, 150);
  };

  const pick = (s: Station) => {
    onChange(s);
    setOpen(false);
  };

  return (
    <div className="field station-input">
      <label htmlFor={id}>{label}</label>
      <input
        id={id}
        role="combobox"
        aria-expanded={open}
        aria-controls={`${id}-list`}
        aria-autocomplete="list"
        autoComplete="off"
        placeholder="City or station code"
        value={text}
        onFocus={(e) => { e.target.select(); search(""); }}
        onBlur={() => setTimeout(() => setOpen(false), 150)}
        onChange={(e) => { setText(e.target.value); onChange(null); search(e.target.value); }}
        onKeyDown={(e) => {
          if (!open || options.length === 0) return;
          if (e.key === "ArrowDown") { e.preventDefault(); setActive((a) => Math.min(a + 1, options.length - 1)); }
          if (e.key === "ArrowUp") { e.preventDefault(); setActive((a) => Math.max(a - 1, 0)); }
          if (e.key === "Enter") { e.preventDefault(); pick(options[active]); }
          if (e.key === "Escape") setOpen(false);
        }}
      />
      {open && options.length > 0 && (
        <ul id={`${id}-list`} role="listbox" className="options">
          {options.map((s, i) => (
            <li key={s.code} role="option" aria-selected={i === active} className={i === active ? "active" : ""}
                onMouseDown={() => pick(s)} onMouseEnter={() => setActive(i)}>
              <span className="code">{s.code}</span>
              <span>{s.name}<small>{s.city}</small></span>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
