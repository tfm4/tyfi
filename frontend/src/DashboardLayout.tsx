import {
  Children,
  isValidElement,
  cloneElement,
  type ReactNode,
  type ReactElement,
} from "react";
import { widgetVisible, type Preferences, type Widget } from "./workspace";
export function DashboardLayout({
  preferences,
  children,
}: {
  preferences: Preferences;
  children: ReactNode;
}) {
  const nodes = new Map<string, ReactElement<Record<string, unknown>>>();
  function collect(children: ReactNode) {
    Children.forEach(children, (child) => {
      if (!isValidElement<Record<string, unknown>>(child)) return;
      const id = child.props["data-widget"];
      if (typeof id === "string") nodes.set(id, child);
      else if (child.props.children) collect(child.props.children as ReactNode);
    });
  }
  collect(children);
  return (
    <div className="custom-dashboard">
      {preferences.widgets
        .filter((id) => widgetVisible(id, preferences))
        .map((id) => {
          const node = nodes.get(id);
          if (!node) return null;
          return cloneElement(node, {
            key: id,
            className: `${node.props.className ?? "card"} ${id === "recent" ? "widget-full" : id === "netWorth" ? "widget-wide" : "widget-small"}`,
          });
        })}
      {!preferences.widgets.some((id) =>
        widgetVisible(id as Widget, preferences),
      ) && (
        <p>
          No dashboard widgets selected. Choose some in Settings → Customize
          Tyfi.
        </p>
      )}
    </div>
  );
}
