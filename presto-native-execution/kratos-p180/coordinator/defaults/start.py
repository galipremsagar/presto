"""Resolve runtime addresses for the bundled, single-GPU SEP18 configuration."""
import datetime
import ipaddress
import os
from pathlib import Path
import re
import socket
import sys

base = Path('/opt/presto-p180')
etc = Path('/opt/presto-server/etc')
role = (base / 'role').read_text().strip()
worker = role == 'worker'
env = os.environ

def configure():
    # A complete site-provided etc mount takes precedence and is never modified.
    if not (etc / '.p180-defaults').exists():
        if not all((etc / f).is_file() for f in ('config.properties','node.properties')):
            sys.exit('An external etc directory must contain config.properties and node.properties')
        print('Using external Presto configuration',flush=True)
        return
    coord = env.get('PRESTO_COORDINATOR_HOST', 'presto-coordinator' if worker else '')
    if coord and not re.fullmatch(r'[a-zA-Z0-9][a-zA-Z0-9.-]{0,252}',coord):
        sys.exit('PRESTO_COORDINATOR_HOST must be a hostname or IPv4 address without a port')
    ip = env.get('PRESTO_NODE_IP')
    if not ip:
        # UDP route lookup only. No packet is transmitted.
        with socket.socket(socket.AF_INET,socket.SOCK_DGRAM) as s:
            s.connect((coord if worker else '192.0.2.1',8080))
            ip = s.getsockname()[0]
    ip = str(ipaddress.IPv4Address(ip))
    node = env.get('PRESTO_NODE_ID',role+'-'+ip.replace('.','-'))
    if not re.fullmatch(r'[A-Za-z0-9_-]+',node):
        sys.exit('Invalid PRESTO_NODE_ID')
    for template,output in [('node.properties.tmpl','node.properties'),('config.properties','config.properties')]:
        body = (base/'etc'/template).read_text().replace('__IP__',ip).replace('__NODEID__',node).replace('__COORD_IP__',coord or ip)
        tmp = etc/(output+'.new')
        tmp.write_text(body)
        tmp.replace(etc/output)
    print('Using bundled qb18final settings for '+role,flush=True)

def devices():
    efa = sorted(p.name for p in Path('/sys/class/infiniband').iterdir())
    default = [r.split()[0] for r in Path('/proc/net/route').read_text().splitlines()[1:] if r.split()[1]=='00000000']
    if not efa or not default:
        sys.exit('Provide an EFA interface and the primary network device, or set UCX_NET_DEVICES')
    return efa[0]+':1,'+default[0]

configure()
if worker:
    env.setdefault('SERVER_START_TIMESTAMP',datetime.datetime.utcnow().strftime('%Y%m%dT%H%M%S'))
    if env.get('PRESTO_UCX_EFA_ENABLED')=='true' and not env.get('UCX_NET_DEVICES'):
        env['UCX_NET_DEVICES']=devices()
if sys.argv[1:]==['--render-only']:
    sys.exit(0)
if worker:
    os.execv('/bin/bash',['bash','/opt/presto_profiling_wrapper.sh',*sys.argv[1:]])
else:
    os.execv('/opt/entrypoint.sh',['/opt/entrypoint.sh',*sys.argv[1:]])
