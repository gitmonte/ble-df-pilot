"""Tiny 1D CNN with distance + direction heads."""

from __future__ import annotations

import torch
import torch.nn as nn

from zerohero_lib.config import DIRECTION_CLASSES, DISTANCE_CLASSES


class TinyZeroHeroCNN(nn.Module):
    def __init__(
        self,
        in_channels: int = 9,
        time_steps: int = 4,
        n_dist: int = len(DISTANCE_CLASSES),
        n_dir: int = len(DIRECTION_CLASSES),
        temporal_pool: bool = False,
    ) -> None:
        super().__init__()
        self.time_steps = time_steps
        if temporal_pool:
            # Wider kernels + pooling so a 120-step (4 s at 30 Hz) window has
            # a useful receptive field. Same head sizes as the 1 Hz model.
            self.backbone = nn.Sequential(
                nn.Conv1d(in_channels, 32, kernel_size=5, padding=2),
                nn.ReLU(),
                nn.MaxPool1d(4),
                nn.Conv1d(32, 48, kernel_size=5, padding=2),
                nn.ReLU(),
                nn.MaxPool1d(3),
                nn.Conv1d(48, 64, kernel_size=3, padding=1),
                nn.ReLU(),
                nn.AdaptiveAvgPool1d(1),
            )
        else:
            self.backbone = nn.Sequential(
                nn.Conv1d(in_channels, 32, kernel_size=3, padding=1),
                nn.ReLU(),
                nn.Conv1d(32, 48, kernel_size=3, padding=1),
                nn.ReLU(),
                nn.Conv1d(48, 64, kernel_size=3, padding=1),
                nn.ReLU(),
                nn.AdaptiveAvgPool1d(1),
            )
        self.dist_head = nn.Linear(64, n_dist)
        self.dir_head = nn.Linear(64, n_dir)

    def forward(self, x: torch.Tensor) -> tuple[torch.Tensor, torch.Tensor]:
        h = self.backbone(x).squeeze(-1)
        return self.dist_head(h), self.dir_head(h)


def count_parameters(model: nn.Module) -> int:
    return sum(p.numel() for p in model.parameters() if p.requires_grad)
