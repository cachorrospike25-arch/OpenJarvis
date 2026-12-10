"""Tests for the social_post tool."""

from __future__ import annotations

import importlib

import pytest

from openjarvis.core.registry import ToolRegistry
from openjarvis.core.types import ToolCall
from openjarvis.security.capabilities import DEFAULT_TOOL_CAPABILITIES
from openjarvis.tools._stubs import ToolExecutor
from openjarvis.tools.social_post import SocialPostTool

X_ENV = {
    "TWITTER_API_KEY": "k",
    "TWITTER_API_SECRET": "s",
    "TWITTER_ACCESS_TOKEN": "t",
    "TWITTER_ACCESS_SECRET": "a",
}


class FakeChannel:
    def __init__(self, ok: bool = True):
        self.ok = ok
        self.sent: list[tuple[str, str, str]] = []

    def send(self, target, text, *, conversation_id=""):
        self.sent.append((target, text, conversation_id))
        return self.ok


def _tool(env, channel=None, created=None):
    channel = channel or FakeChannel()

    def factory(key):
        if created is not None:
            created.append(key)
        return channel

    return SocialPostTool(channel_factory=factory, environ=env), channel


def test_posts_on_x():
    created: list[str] = []
    tool, channel = _tool(X_ENV, created=created)
    result = tool.execute(network="Twitter", text="Bom dia!")
    assert result.success
    assert created == ["twitter"]
    assert channel.sent == [("", "Bom dia!", "")]


def test_x_length_limit():
    tool, channel = _tool(X_ENV)
    result = tool.execute(network="x", text="a" * 281)
    assert result.success is False and channel.sent == []


def test_missing_credentials_named():
    tool, channel = _tool({})
    result = tool.execute(network="mastodon", text="oi")
    assert result.success is False
    assert "MASTODON_ACCESS_TOKEN" in result.content
    assert channel.sent == []


def test_mastodon_defaults_to_public():
    env = {"MASTODON_API_BASE_URL": "https://m.social", "MASTODON_ACCESS_TOKEN": "t"}
    tool, channel = _tool(env)
    assert tool.execute(network="mastodon", text="oi").success
    assert channel.sent[0][0] == "public"


@pytest.mark.parametrize("network", ["reddit", "telegram", "discord"])
def test_target_required(network):
    env = {
        "REDDIT_CLIENT_ID": "1",
        "REDDIT_CLIENT_SECRET": "2",
        "REDDIT_USERNAME": "3",
        "TELEGRAM_BOT_TOKEN": "4",
        "DISCORD_BOT_TOKEN": "5",
    }
    tool, channel = _tool(env)
    assert tool.execute(network=network, text="oi").success is False
    assert tool.execute(network=network, text="oi", target="abc").success


def test_refused_and_raising_channels_fail_cleanly():
    tool, _ = _tool(X_ENV, channel=FakeChannel(ok=False))
    assert tool.execute(network="x", text="oi").success is False

    class Boom:
        def send(self, *a, **k):
            raise RuntimeError("401")

    tool, _ = _tool(X_ENV, channel=Boom())
    result = tool.execute(network="x", text="oi")
    assert result.success is False and "401" in result.content


def test_unknown_network_and_empty_text():
    tool, _ = _tool(X_ENV)
    assert tool.execute(network="orkut", text="oi").success is False
    assert tool.execute(network="x", text="  ").success is False


def test_configured_networks():
    tool, _ = _tool({**X_ENV, "TELEGRAM_BOT_TOKEN": "t"})
    assert tool.configured_networks() == ["x", "telegram"]


def test_requires_confirmation_through_executor():
    tool, channel = _tool(X_ENV)
    executor = ToolExecutor([tool], interactive=True, confirm_callback=lambda _p: False)
    result = executor.execute(
        ToolCall(id="1", name="social_post", arguments='{"network":"x","text":"oi"}')
    )
    assert result.success is False and channel.sent == []

    executor = ToolExecutor([tool], interactive=True, confirm_callback=lambda _p: True)
    result = executor.execute(
        ToolCall(id="2", name="social_post", arguments='{"network":"x","text":"oi"}')
    )
    assert result.success and channel.sent


def test_registered():
    import openjarvis.tools as tools_pkg
    import openjarvis.tools.social_post as module

    assert "social_post" in tools_pkg._BUILTIN_TOOL_MODULES
    importlib.reload(module)
    assert ToolRegistry.contains("social_post")
    assert DEFAULT_TOOL_CAPABILITIES["social_post"]
