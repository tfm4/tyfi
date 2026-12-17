import { useRef, useState, type KeyboardEvent } from "react";
import { GripVertical } from "lucide-react";
import { api, ApiError } from "./api";
import {
  featureNames,
  widgetNames,
  presets,
  type Preferences,
  type Feature,
  type Widget,
} from "./workspace";
import { Button } from "./components/ui/button";
import "./customize.css";
export function Customize({
  value,
  onSaved,
  initial = false,
}: {
  value: Preferences;
  onSaved: (p: Preferences) => void;
  initial?: boolean;
}) {
  const [features, setFeatures] = useState(value.features),
    [widgets, setWidgets] = useState(value.widgets),
    [busy, setBusy] = useState(false),
    [error, setError] = useState("");
  const [dragged, setDragged] = useState<Widget | null>(null);
  const [dropTarget, setDropTarget] = useState<Widget | null>(null);
  const [keyboard, setKeyboard] = useState<Widget | null>(null);
  const [announcement, setAnnouncement] = useState("");
  const originalOrder = useRef<Widget[]>([]);
  async function save() {
    setBusy(true);
    setError("");
    try {
      onSaved(
        await api<Preferences>("/workspace", {
          method: "PUT",
          body: JSON.stringify({
            ...value,
            features,
            widgets,
            theme: "dark",
            configured: true,
          }),
        }),
      );
    } catch (e) {
      setError(
        e instanceof ApiError && e.status === 409
          ? "Another window changed your workspace. Use Refresh view, then reapply your choices."
          : (e as Error).message,
      );
    } finally {
      setBusy(false);
    }
  }
  function move(id: Widget, target: Widget) {
    const from = widgets.indexOf(id),
      to = widgets.indexOf(target);
    if (from < 0 || to < 0 || from === to) return;
    const next = [...widgets];
    next.splice(from, 1);
    next.splice(to, 0, id);
    setWidgets(next);
    setAnnouncement(
      `${widgetNames[id]} moved to position ${to + 1} of ${widgets.length}.`,
    );
  }

  function reorderKey(e: KeyboardEvent<HTMLButtonElement>, id: Widget) {
    if (e.key === " " || e.key === "Enter") {
      e.preventDefault();
      if (keyboard === id) {
        setKeyboard(null);
        setAnnouncement(`${widgetNames[id]} placed.`);
      } else {
        originalOrder.current = [...widgets];
        setKeyboard(id);
        setAnnouncement(
          `${widgetNames[id]} picked up. Use arrow keys to move, Space to place, or Escape to cancel.`,
        );
      }
    } else if (
      keyboard === id &&
      (e.key === "ArrowUp" || e.key === "ArrowDown")
    ) {
      e.preventDefault();
      const index = widgets.indexOf(id) + (e.key === "ArrowUp" ? -1 : 1);
      if (widgets[index]) move(id, widgets[index]);
    } else if (keyboard === id && e.key === "Escape") {
      e.preventDefault();
      setWidgets(originalOrder.current);
      setKeyboard(null);
      setAnnouncement("Reordering cancelled.");
    }
  }

  return (
    <section
      className="card customize"
      aria-label={initial ? "Set up your workspace" : "Customize Tyfi"}
    >
      <h2>{initial ? "Make Tyfi your own" : "Customize Tyfi"}</h2>
      <p>
        Choose the tools you need. Hidden features keep their records, and
        account inclusion still controls net worth. You can change this anytime
        in Settings.
      </p>
      <div className="preset-grid">
        {Object.entries(presets).map(([name, p]) => (
          <button
            type="button"
            disabled={busy}
            className="preset-choice"
            key={name}
            onClick={() => {
              setFeatures([...p.features]);
              setWidgets([...p.widgets]);
            }}
          >
            <strong>{name}</strong>
            <span>{p.description}</span>
          </button>
        ))}
      </div>
      <fieldset disabled={busy}>
        <legend>Features</legend>
        <div className="feature-choices">
          {Object.entries(featureNames).map(([id, name]) => (
            <label key={id}>
              <input
                type="checkbox"
                checked={features.includes(id as Feature)}
                onChange={(e) =>
                  setFeatures((rows) =>
                    e.target.checked
                      ? [...rows, id as Feature]
                      : rows.filter((x) => x !== id),
                  )
                }
              />
              <span>{name}</span>
            </label>
          ))}
        </div>
      </fieldset>
      <fieldset disabled={busy}>
        <legend>Dashboard widgets</legend>
        <p className="tiny">
          Drag the handles to arrange your dashboard. A widget also needs its
          feature enabled. For keyboard use, pick up a handle with Space, move
          with arrow keys, then press Space to place it.
        </p>
        {widgets.map((id) => (
          <div
            className={`widget-choice ${dragged === id || keyboard === id ? "widget-dragging" : ""} ${dropTarget === id ? "widget-drop-target" : ""}`}
            key={id}
            data-widget-id={id}
            onDragOver={(e) => {
              if (busy || !dragged || dragged === id) return;
              e.preventDefault();
              e.dataTransfer.dropEffect = "move";
              setDropTarget(id);
            }}
            onDrop={(e) => {
              e.preventDefault();
              if (!busy && dragged) move(dragged, id);
              setDragged(null);
              setDropTarget(null);
            }}
          >
            <button
              type="button"
              className="widget-handle"
              aria-label={`Drag ${widgetNames[id]}`}
              aria-pressed={keyboard === id}
              draggable={!busy}
              disabled={busy}
              onKeyDown={(e) => reorderKey(e, id)}
              onDragStart={(e) => {
                setKeyboard(null);
                setDragged(id);
                e.dataTransfer.effectAllowed = "move";
                e.dataTransfer.setData("text/plain", id);
              }}
              onDragEnd={() => {
                setDragged(null);
                setDropTarget(null);
              }}
            >
              <GripVertical size={18} aria-hidden="true" />
            </button>
            <label>
              <input
                type="checkbox"
                checked
                onChange={() =>
                  setWidgets((rows) => rows.filter((x) => x !== id))
                }
              />
              <span>{widgetNames[id]}</span>
            </label>
          </div>
        ))}
        {(Object.keys(widgetNames) as Widget[])
          .filter((id) => !widgets.includes(id))
          .map((id) => (
            <label className="widget-choice" key={id}>
              <input
                type="checkbox"
                checked={false}
                onChange={() => setWidgets((rows) => [...rows, id])}
              />
              <span>{widgetNames[id]}</span>
            </label>
          ))}
      </fieldset>
      <p className="finance-sr" aria-live="polite">
        {announcement}
      </p>
      {error && (
        <p role="alert" className="error">
          {error}
        </p>
      )}
      <Button disabled={busy} onClick={() => void save()}>
        {busy
          ? "Saving…"
          : initial
            ? "Open my workspace"
            : "Save customization"}
      </Button>
    </section>
  );
}
