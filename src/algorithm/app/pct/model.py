# DRL_GAT and load_policy adapted from https://github.com/alexfrom0815/Online-3D-BPP-PCT
# (model.py, tools.py; commit 5e7b423), MIT License. See LICENSE_PCT in this folder.
from math import sqrt

import torch
import torch.nn as nn

from .attention_model import AttentionModel
from .tools import init


class DRL_GAT(nn.Module):
    def __init__(self, embedding_size=64, hidden_size=128, gat_layer_num=1,
                 internal_node_holder=80, internal_node_length=6, leaf_node_holder=50):
        super().__init__()
        self.actor = AttentionModel(embedding_size, hidden_size, n_encode_layers=gat_layer_num, n_heads=1,
                                    internal_node_holder=internal_node_holder,
                                    internal_node_length=internal_node_length,
                                    leaf_node_holder=leaf_node_holder)
        init_ = lambda m: init(m, nn.init.orthogonal_, lambda x: nn.init.constant_(x, 0), sqrt(2))
        self.critic = init_(nn.Linear(embedding_size, 1))

    def forward(self, items, deterministic=False, normFactor=1, evaluate=False):
        o, p, dist_entropy, hidden, _ = self.actor(items, deterministic, normFactor=normFactor, evaluate=evaluate)
        return o, p, dist_entropy, self.critic(hidden)


def load_policy(load_path, policy):
    state = torch.load(load_path, map_location="cpu", weights_only=False)
    if len(state) == 2:
        state, _ob_rms = state
    out = {}
    for k, v in state.items():
        if "actor.embedder.layers" in k:
            k = k.replace("module.weight", "weight")
        else:
            k = k.replace("module.", "")
        k = k.replace("add_bias.", "").replace("_bias", "bias")
        out[k] = v.squeeze(dim=-1) if len(v.size()) <= 3 else v
    policy.load_state_dict(out, strict=True)
    return policy
