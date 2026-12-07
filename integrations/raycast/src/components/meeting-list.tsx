import { Action, ActionPanel, Icon, List } from "@raycast/api";
import { useCallback, useState } from "react";
import { api, dateLabel } from "../lib/meetings";
import { useLoad } from "../lib/use-load";
import { MeetingActions, MeetingPane } from "./meeting";
import AskEuraikaNotetaker from "../ask-euraika-notetaker";

export default function MeetingList({ search = false }: { search?: boolean }) {
  const [query, setQuery] = useState("");
  const [selected, setSelected] = useState<string | null>(null);
  const { value, error, loading, reload } = useLoad(
    useCallback(
      (signal) =>
        query.trim()
          ? api.search(query, 100, signal)
          : api.recent(undefined, 100, signal),
      [query],
    ),
    250,
  );
  const active = selected ?? value?.[0]?.id;
  const fallback = (
    <Action.Push
      title="Ask Euraika-Notetaker"
      icon={Icon.Message}
      target={<AskEuraikaNotetaker initialQuestion={query} />}
    />
  );
  return (
    <List
      isLoading={loading}
      isShowingDetail={!!value?.length}
      filtering={false}
      navigationTitle={search ? "Search Meetings" : "Recent Meetings"}
      searchBarPlaceholder="Search meeting titles, notes, and transcripts"
      searchText={query}
      onSearchTextChange={setQuery}
      onSelectionChange={setSelected}
      actions={
        <ActionPanel>
          {fallback}
          <Action
            title="Refresh"
            onAction={reload}
            icon={Icon.ArrowClockwise}
          />
        </ActionPanel>
      }
    >
      <List.EmptyView
        icon="icon.png"
        title={
          loading
            ? "Euraika-Notetaker is reading your meetings."
            : error
              ? "Meetings are unavailable."
              : query.trim()
                ? "No meetings match your search."
                : "Your recorded meetings will appear here."
        }
        description={
          error ??
          (loading ? undefined : "You can ask Euraika-Notetaker a question.")
        }
      />
      {/* shortcut: MCP search returns at most 100 matches, add paging when the server supports it. */}
      <List.Section
        subtitle={
          value?.length === 100 ? "Showing up to 100 meetings" : undefined
        }
      >
        {value?.map((row) => (
          <List.Item
            key={row.id}
            id={row.id}
            title={row.title || "Untitled meeting"}
            icon="icon.png"
            accessories={[{ text: dateLabel(row.start) }]}
            detail={active === row.id ? <MeetingPane id={row.id} /> : undefined}
            actions={
              <ActionPanel>
                <MeetingActions row={row} />
                {fallback}
                <Action
                  title="Refresh"
                  icon={Icon.ArrowClockwise}
                  onAction={reload}
                />
              </ActionPanel>
            }
          />
        ))}
      </List.Section>
    </List>
  );
}
