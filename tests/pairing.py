"""Run with .venv/bin/python tests/pairing.py."""
import json, os, sys, tempfile, threading, time, socket
from pathlib import Path
from urllib import request, error
from concurrent.futures import ThreadPoolExecutor
from unittest.mock import patch
import uvicorn

sys.path.insert(0,str(Path(__file__).resolve().parents[1]))
with tempfile.TemporaryDirectory() as tmp:
    os.environ.update(API_TOKEN="admin-test", ROOT_PATH="/media", DOWNLOAD_DIR=tmp+"/downloads")
    from app import devices, server
    devices.ROOT = Path(tmp)/"auth"
    code = devices.issue()
    for _ in range(5):
        assert not devices.exchange("wrong","Chrome")
    assert not devices.exchange(code,"Chrome")
    code = devices.issue()
    with patch.object(devices.time,"time",return_value=time.time()+61):
        assert not devices.exchange(code,"Chrome")
    with ThreadPoolExecutor(4) as pool:
        assert sum(bool(x) for x in pool.map(lambda _:devices.exchange(code,"Chrome"),range(4))) == 1
    server.downloader._pump = lambda: None
    sock = socket.socket()
    sock.bind(("127.0.0.1",0))
    addr = "http://127.0.0.1:%s/api/" % sock.getsockname()[1]
    api = uvicorn.Server(uvicorn.Config(server.app,root_path="/media",log_level="error"))
    t = threading.Thread(target=api.run,kwargs={"sockets":[sock]},daemon=True)
    t.start()
    while not api.started: time.sleep(.02)
    def call(path,token="",body=None,status=200,method=None):
        req = request.Request(addr+path,json.dumps(body).encode() if body else None,
                              {"X-API-Token":token,"Content-Type":"application/json"},
                              method=method)
        try: response = request.urlopen(req,timeout=4)
        except error.HTTPError as exc: response = exc
        assert response.status == status, (path,response.status,status)
        return response.read()
    def pair(client):
        body = dict(code=devices.issue(),client=client)
        result = json.loads(call("pair",body=body))
        call("pair",body=body,status=401)
        return result
    a,b = pair("Android"),pair("Chrome")
    x,y = a["token"],b["token"]
    job = json.loads(call("download",x,{"url":"https://www.instagram.com/reel/example/"}))["jobs"][0]
    assert job["owner"] == a["id"]
    path = "jobs/"+job["id"]
    call(path,x)
    call(path,y,status=404)
    call(path,y,status=404,method="DELETE")
    call(path,x,method="DELETE")
    call("jobs",x,status=403)
    call("jobs","admin-test")
    call("files",x,status=403)
    file = server.DOWNLOAD_DIR/a["id"]/"demo.mp4"
    file.parent.mkdir()
    file.write_bytes(b"example")
    link = "file/"+a["id"]+"/demo.mp4"
    assert call(link,x) == b"example"
    call(link,y,status=404)
    call("file/"+b["id"]+"/../"+a["id"]+"/demo.mp4",y,status=404)
    with patch.object(sys,"argv",["media-dl","revoke",a["id"]]): devices.main()
    call(path,x,status=401)
    call(link,x,status=401)
    assert devices.identify(y) == b["id"]
    api.should_exit=True
    t.join()
    print("Pairing, isolation and revocation passed")
