"""Post to social networks and messengers through the existing channel adapters.

``social_post`` lets the agent publish on X/Twitter, Mastodon and Reddit, or
send a message on Telegram and Discord, by reusing the channel backends in
:mod:`openjarvis.channels` with credentials from environment variables (the
same ones ``jarvis channel`` uses). Publishing speaks for the user in public,
so the tool is declared ``requires_confirmation=True``: the executor asks the
user before every post.
"""

from __future__ import annotations

from typing import Any, Callable, Optional

from openjarvis.core.registry import ToolRegistry
from openjarvis.core.types import ToolResult
from openjarvis.tools._stubs import BaseTool, ToolSpec

# network name the model may use -> (channel registry key, default target,
# environment variables that must be set, what ``target`` means)
NETWORKS: dict[str, tuple[str, str, tuple[str, ...], str]] = {
    "x": (
        "twitter",
        "",
        (
            "TWITTER_API_KEY",
            "TWITTER_API_SECRET",
            "TWITTER_ACCESS_TOKEN",
            "TWITTER_ACCESS_SECRET",
        ),
        "ignored (posts to your timeline)",
    ),
    "mastodon": (
        "mastodon",
        "public",
        ("MASTODON_API_BASE_URL", "MASTODON_ACCESS_TOKEN"),
        "visibility (public, unlisted, private) or @user for a DM",
    ),
    "reddit": (
        "reddit",
        "",
        ("REDDIT_CLIENT_ID", "REDDIT_CLIENT_SECRET", "REDDIT_USERNAME"),
        "subreddit name without r/",
    ),
    "telegram": (
        "telegram",
        "",
        ("TELEGRAM_BOT_TOKEN",),
        "chat id",
    ),
    "discord": (
        "discord",
        "",
        ("DISCORD_BOT_TOKEN",),
        "channel id",
    ),
}
_ALIASES = {"twitter": "x", "x.com": "x", "toot": "mastodon"}
_MAX_TEXT = 5000


def _default_factory(key: str) -> Any:
    import openjarvis.channels  # noqa: F401 -- registers the adapters
    from openjarvis.core.registry import ChannelRegistry

    return ChannelRegistry.create(key)


@ToolRegistry.register("social_post")
class SocialPostTool(BaseTool):
    """Publish a post or message on a social network (asks first)."""

    tool_id = "social_post"
    is_local = False

    def __init__(
        self,
        channel_factory: Optional[Callable[[str], Any]] = None,
        environ: Optional[dict[str, str]] = None,
    ) -> None:
        self._factory = channel_factory or _default_factory
        self._environ = environ

    def _env(self) -> dict[str, str]:
        if self._environ is not None:
            return self._environ
        import os

        return dict(os.environ)

    @property
    def spec(self) -> ToolSpec:
        targets = "; ".join(f"{name}: {info[3]}" for name, info in NETWORKS.items())
        return ToolSpec(
            name="social_post",
            description=(
                "Publish on the user's social networks; the user confirms every "
                "post. Networks: x (X/Twitter, 280 chars), mastodon, reddit, "
                "telegram, discord. Meaning of 'target' per network: "
                f"{targets}. Write the exact final text; never post without "
                "the user asking for it."
            ),
            parameters={
                "type": "object",
                "properties": {
                    "network": {"type": "string", "enum": sorted(NETWORKS)},
                    "text": {"type": "string", "description": "Exact text."},
                    "target": {"type": "string"},
                    "reply_to": {
                        "type": "string",
                        "description": "Optional post/thread id to reply to.",
                    },
                },
                "required": ["network", "text"],
            },
            category="social",
            requires_confirmation=True,
        )

    def configured_networks(self) -> list[str]:
        env = self._env()
        return [
            name
            for name, (_, _, needed, _) in NETWORKS.items()
            if all(env.get(var) for var in needed)
        ]

    def execute(self, **params: Any) -> ToolResult:
        raw = str(params.get("network", "")).strip().lower()
        network = _ALIASES.get(raw, raw)
        text = str(params.get("text", "")).strip()
        if network not in NETWORKS:
            return self._fail(f"Unknown network {raw!r}.")
        if not text:
            return self._fail("Nothing to post: 'text' is empty.")
        if len(text) > _MAX_TEXT:
            return self._fail(f"Text too long ({len(text)} chars).")
        key, default_target, needed, target_help = NETWORKS[network]
        if network == "x" and len(text) > 280:
            return self._fail(f"X posts are limited to 280 chars ({len(text)}).")

        env = self._env()
        missing = [var for var in needed if not env.get(var)]
        if missing:
            return self._fail(
                f"{network} is not connected; set {', '.join(missing)} "
                "(see docs/user-guide/jarvis-pessoal.md)."
            )
        target = str(params.get("target", "") or default_target).strip()
        if not target and network in {"reddit", "telegram", "discord"}:
            return self._fail(f"Missing 'target' ({target_help}).")

        try:
            channel = self._factory(key)
            ok = channel.send(
                target, text, conversation_id=str(params.get("reply_to", "") or "")
            )
        except Exception as exc:  # adapters raise on network/auth errors
            return self._fail(f"Posting on {network} failed: {exc}")
        if not ok:
            return self._fail(f"{network} refused the post (check the credentials).")
        return ToolResult(
            tool_name="social_post",
            content=f"Posted on {network}.",
            metadata={"network": network, "target": target},
        )

    @staticmethod
    def _fail(message: str) -> ToolResult:
        return ToolResult(tool_name="social_post", content=message, success=False)


__all__ = ["NETWORKS", "SocialPostTool"]
