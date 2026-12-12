#include <open.mp>
#include <cef>

public OnCefTestEvent(player_id, CEF_ValueType:type, Float:value, data)
{
	printf("[selftest] event from %d", player_id);
	return 1;
}

public OnCefInitialize(player_id, success)
{
	printf("[selftest] OnCefInitialize player=%d success=%d", player_id, success);
	return 1;
}

public OnCefBrowserCreated(player_id, browser_id, status_code)
{
	printf("[selftest] browser %d status=%d", browser_id, status_code);
	return 1;
}

public OnGameModeInit()
{
	printf("[selftest] OnGameModeInit start");
	new r = cef_subscribe("test_event", "OnCefTestEvent");
	printf("[selftest] cef_subscribe -> %d", r);
	new p = cef_player_has_plugin(0);
	printf("[selftest] cef_player_has_plugin(0) -> %d", p);
	printf("[selftest] OnGameModeInit done");
	SetTimer("CefTimer", 2000, false);
	return 1;
}

forward CefTimer();
public CefTimer()
{
	printf("[selftest] timer tick, server alive with cef loaded");
	return 1;
}

public OnPlayerSpawn(playerid) { return 1; }

