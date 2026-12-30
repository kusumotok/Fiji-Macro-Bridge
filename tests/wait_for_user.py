"""MCP integration checks for an isolated, GUI-capable Fiji or IJ1 test process."""
import asyncio
import base64
import json

from mcp_client_compat import connect, is_error, mime_type, tool_list

from macro_jobs import server_params


async def check(port, ui_home=None, executable=None):
    params = server_params(port, executable)
    async with connect(params) as original:
        initial = await original.call_tool("run_macro", {
            "macro": 'waitForUser("repeat"); waitForUser("repeat"); return "resumed";'
        })
        assert not is_error(initial), initial
        paused = json.loads(initial.content[0].text)
        assert paused["state"] == "waiting_for_user", paused

    # The server exits with its stdio client. Only Fiji can hold the prompt across this boundary.
    async with connect(params) as client:

        async def call(tool, **args):
            response = await client.call_tool(tool, args)
            assert not is_error(response), (tool, response.content)
            return json.loads(response.content[0].text)

        async def reject(tool, expected, **args):
            response = await client.call_tool(tool, args)
            assert is_error(response) and expected in response.content[0].text, (tool, response.content)

        async def pause(macro):
            async with asyncio.timeout(5):
                result = await call("run_macro", macro=macro)
            assert result["state"] == "waiting_for_user", result
            return result

        async def respond(prompt, **args):
            return await call("wait_macro", job_id=prompt["job_id"], pause_id=prompt["pause_id"], **args)

        recovered = await call("wait_macro")
        assert recovered["pause_id"] == paused["pause_id"] and recovered["job_id"] == paused["job_id"]
        request = {"job_id": paused["job_id"], "pause_id": paused["pause_id"], "resume": True}
        attempts = await asyncio.gather(*(client.call_tool("wait_macro", request) for _ in range(2)))
        assert sum(not is_error(a) for a in attempts) == 1, attempts
        next_prompt = await call("wait_macro")
        assert next_prompt["message"] == "repeat" and next_prompt["pause_id"] != paused["pause_id"]
        assert (await respond(next_prompt, resume=True))["result"] == "resumed"
        print("PASS stdio restart and concurrent duplicate resume", flush=True)

        prompt = await pause(
            'newImage("Wait test", "8-bit black", 64, 64, 1); original=getImageID(); x=42; '
            'waitForUser("ROI", "Draw a rectangle\\nConfirm when ready"); '
            'getSelectionBounds(a,b,c,d); return ""+x+","+a+","+b+","+c+","+d+","+(original==getImageID());'
        )
        assert prompt["title"] == "ROI" and prompt["message"] == "Draw a rectangle\nConfirm when ready", prompt
        assert prompt["image_at_pause"]["title"] == "Wait test" and not prompt["batch_mode"], prompt
        pid = prompt["pause_id"]
        await reject("run_macro", "paused", macro='return "unrelated";')
        await reject("run_macro", "pause_id", macro='return "stale";', pause_id="stale")
        await reject("wait_macro", "pause_id", resume=True)
        await reject("wait_macro", "either", resume=True, cancel=True, pause_id=pid)
        await reject("wait_macro", "pause_id", resume=True, pause_id="stale")
        assert (await call("wait_macro", wait_ms=0))["pause_id"] == pid
        helper = await call("run_macro", pause_id=pid, macro='x=3; makeRectangle(3,4,10,11); return ""+getImageID();')
        assert helper["result"] == str(prompt["image_at_pause"]["id"]), helper
        assert helper["parent_job_id"] == prompt["job_id"] and helper["state"] == "done"
        assert (await call("wait_macro", job_id=helper["job_id"])) == helper
        assert (await call("wait_macro"))["pause_id"] == pid
        png = await client.call_tool("get_image_content", {})
        assert not is_error(png) and base64.b64decode(png.content[0].data).startswith(b"\x89PNG"), png
        assert isinstance((await call("get_results"))["rows"], list)
        result = await respond(prompt, resume=True)
        assert result["state"] == "done" and result["result"] == "42,3,4,10,11,1", result
        assert result["active"] == prompt["image_at_pause"]
        await reject("wait_macro", "pause_id", resume=True, pause_id=pid)
        await reject("run_macro", "pause_id", macro='return "stale";', pause_id=pid)
        print("PASS ROI, image, results, identity, stale requests", flush=True)

        prompt = await pause('waitForUser("確認", "OK\\nOK"); waitForUser("second"); rename("SHOULD NOT RUN");')
        assert prompt["title"] == "確認" and prompt["message"] == "OK\nOK", prompt
        second = await respond(prompt, resume=True)
        assert second["message"] == "second" and second["pause_id"] != prompt["pause_id"], second
        await reject("wait_macro", "pause_id", cancel=True, pause_id=prompt["pause_id"])
        canceled = await respond(second, cancel=True)
        assert canceled["state"] == "canceled" and await call("wait_macro") == canceled, canceled
        assert (await call("run_macro", macro="return getTitle();"))["result"] == "Wait test"
        print("PASS repeated prompt, cancellation and recovery", flush=True)

        prompt = await pause('waitForUser("set ROI"); return "ok";')
        pid = prompt["pause_id"]
        for invalid in [
            "missingFunction();", 'waitForUser("nested");', 'getBoolean("unexpected");',
            'getString("input", "unsafe");', 'open(getDirectory("temp")+"missing-bridge-test.tif");',
            'exit("intentional exit");',
        ]:
            await reject("run_macro", "failed", pause_id=pid, macro=invalid + 'rename("BAD");')
            assert (await call("wait_macro"))["pause_id"] == pid
            assert (await call("run_macro", pause_id=pid, macro="return getTitle();"))["result"] == "Wait test"
        if ui_home is not None:
            # A Java plugin can bypass IJM's duplicate waitForUser guard.
            # The bridge must stop just the helper and leave the parent paused.
            async with asyncio.timeout(5):
                await reject("run_macro", "Nested helper waitForUser", pause_id=pid,
                             macro='call("PromptButtons.nestedHelper"); rename("BAD");')
            assert (await call("wait_macro"))["pause_id"] == pid
            assert (await call("run_macro", pause_id=pid, macro="return getTitle();"))["result"] == "Wait test"
            print("PASS direct Java nested helper dialog canceled without resuming parent", flush=True)

        helper = await call("run_macro", pause_id=pid, macro='wait(1400); return "child";', wait_ms=0)
        assert helper["state"] == "running"
        await reject("wait_macro", "Helper running", resume=True, pause_id=pid)
        await reject("wait_macro", "Helper running", cancel=True, pause_id=pid)
        await reject("run_macro", "Helper running", macro="wait(1);", pause_id=pid)
        await reject("get_image_content", "Helper running")
        assert (await call("wait_macro", job_id=helper["job_id"]))["result"] == "child"
        for _ in range(6):
            assert (await call("run_macro", pause_id=pid, macro='return "helper";'))["state"] == "done"
        assert (await respond(prompt, resume=True))["result"] == "ok"
        print("PASS helper failure isolation, concurrent requests and pinned parent", flush=True)

        prompt = await pause('original=getImageID(); waitForUser("Switch"); close(); selectImage(original); return getTitle();')
        await call("run_macro", pause_id=prompt["pause_id"], macro='newImage("Other", "8-bit", 4, 4, 1);')
        await reject("run_macro", "Active image changed", pause_id=prompt["pause_id"], macro='rename("BAD");')
        await reject("get_image_content", "Active image changed")
        assert (await respond(prompt, resume=True))["result"] == "Wait test"
        print("PASS changed target protection", flush=True)

        for action in ("resume", "cancel"):
            prompt = await pause(
                'setBatchMode(true); newImage("Hidden", "8-bit black", 12, 12, 1); '
                'waitForUser("hidden"); t=getTitle(); close(); setBatchMode(false); return t;'
            )
            assert prompt["batch_mode"] and "image_at_pause" not in prompt
            await reject("run_macro", "Batch-mode", macro="makeRectangle(1,2,3,4);", pause_id=prompt["pause_id"])
            await reject("get_image_content", "Batch-mode")
            result = await respond(prompt, **{action: True})
            if action == "resume":
                assert result["result"] == "Hidden", result
            else:
                assert result["state"] == "canceled", result
            assert (await call("run_macro", macro="return getTitle();"))["result"] == "Wait test"
        print("PASS batch-mode guard, resume, cancel and recovery", flush=True)

        prompt = await pause('print("start"); waitForUser("ready"); print("end");')
        assert prompt["log"] == ["start"], prompt
        cursor = prompt["log_total_lines"]
        assert "log" not in await call("wait_macro", log_from=cursor)
        tail = await respond(prompt, resume=True, log_from=cursor)
        assert tail["log"] == ["end"] and tail["log_lines_added"] == 2, tail
        assert (await call("wait_macro"))["log"] == ["start", "end"]
        result = await call("run_macro", macro='print("\\\\Clear"); for(i=0;i<65;i++) print("row"+i);')
        assert result["log_reset"] and result["log_omitted"] == 15, result
        assert result["log"] == [f"row{i}" for i in range(15, 65)]
        result = await call("run_macro", macro='s="a"; for(i=0;i<14;i++) s+=s; print(s);')
        assert result["log_truncated"] and len(result["log"][0]) == 8192
        print("PASS incremental log, replay, clear and bounded output", flush=True)

        if ui_home is not None:
            result = await call("run_macro", macro='call("PromptButtons.unrelated"); wait(1100); return "untouched";')
            assert result.get("result") == "untouched", result
            print("PASS unrelated prompt ignored", flush=True)
            for button in ("OK", "Cancel"):
                prompt = await pause(
                    f'call("PromptButtons.arm", "{button}"); '
                    'waitForUser("Button test", "Confirm"); return "button confirmed";'
                )
                (ui_home / f"{button}.click").touch()
                for _ in range(80):
                    status = await call("wait_macro", job_id=prompt["job_id"], wait_ms=100)
                    if status["state"] in ("done", "canceled"):
                        break
                    await asyncio.sleep(0.05)
                if button == "OK":
                    assert status.get("result") == "button confirmed", status
                else:
                    assert status["state"] == "canceled", status
                for _ in range(60):
                    if (ui_home / f"{button}.clean").exists():
                        break
                    await asyncio.sleep(0.05)
                else:
                    raise AssertionError(f"Interpreter still active after {button}")
            print("PASS native AWT OK and Cancel buttons, interpreter cleanup", flush=True)
