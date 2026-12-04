"""``DoorLimitTest`` for the Python airlock: the calls a person may make through one pod's door, the pod's share of the
install's figure, over the 60 seconds before each call, by the token's ``sub``."""

import threading

import pytest

from aisolate_airlock.door import DoorLimit

START = 1000.0


class Clock:
    """``time.monotonic`` as a test sets it."""

    def __init__(self):
        self.now = START

    def __call__(self) -> float:
        return self.now


@pytest.mark.parametrize(("seconds", "passes"), [(59.999, False), (60.0, True), (60.001, True)],
                         ids=["59.999 s", "60.000 s", "60.001 s"])
def test_given_a_limit_of_two_filled_at_0_and_59_seconds_when_a_third_call_comes_then_it_passes_once_the_first_left(
        seconds, passes):
    # Arrange: the window slides with each call; a calendar minute would have let 60.000 and 59.999 alike through, or
    # neither
    clock = Clock()
    limit = DoorLimit(2, 1, clock=clock)
    first = limit.try_acquire("u-eric")
    clock.now = START + 59
    second = limit.try_acquire("u-eric")
    clock.now = START + seconds

    # Act
    third = limit.try_acquire("u-eric")

    # Assert
    assert (first, second) == (True, True)
    assert third is passes


def test_given_thirty_calls_a_minute_over_three_pods_when_a_person_calls_eleven_times_then_ten_pass():
    # Arrange: the pods of a version together never pass the install's figure
    limit = DoorLimit(30, 3, clock=Clock())

    # Act
    calls = [limit.try_acquire("u-eric") for _ in range(11)]

    # Assert
    assert calls == [True] * 10 + [False]


def test_given_more_pods_than_calls_when_a_person_calls_twice_then_one_passes():
    # Arrange: a pod's share is never below one, or a person could call nowhere
    limit = DoorLimit(2, 3, clock=Clock())

    # Act
    first = limit.try_acquire("u-eric")
    second = limit.try_acquire("u-eric")

    # Assert
    assert (first, second) == (True, False)


def test_given_three_pods_when_the_limit_is_named_then_it_is_the_installs_figure_not_the_pods_share():
    # Arrange
    limit = DoorLimit(30, 3, clock=Clock())

    # Act
    named = limit.calls_per_minute

    # Assert: what the caller is told is the figure its install set
    assert named == 30


def test_given_one_person_at_the_limit_when_another_calls_then_the_other_passes():
    # Arrange
    limit = DoorLimit(1, 1, clock=Clock())
    limit.try_acquire("u-eric")

    # Act
    nora = limit.try_acquire("u-nora")
    eric = limit.try_acquire("u-eric")

    # Assert: each person has a window of their own
    assert (nora, eric) == (True, False)


def test_given_a_refused_call_when_the_first_call_leaves_the_window_then_the_refused_one_did_not_count():
    # Arrange: a refused call would otherwise keep a client that retries refused for good
    clock = Clock()
    limit = DoorLimit(1, 1, clock=clock)
    limit.try_acquire("u-eric")
    clock.now = START + 30
    refused = limit.try_acquire("u-eric")
    clock.now = START + 60.001

    # Act
    after_the_first = limit.try_acquire("u-eric")

    # Assert
    assert refused is False
    assert after_the_first is True


def test_given_people_who_called_over_a_minute_ago_when_someone_calls_then_only_the_last_minutes_are_remembered():
    # Arrange: eric at 0 s and nora at 30 s; leo calls at 70 s, when eric's window is empty
    clock = Clock()
    limit = DoorLimit(30, 1, clock=clock)
    limit.try_acquire("u-eric")
    clock.now = START + 30
    limit.try_acquire("u-nora")
    clock.now = START + 70

    # Act
    limit.try_acquire("u-leo")

    # Assert: eric, who called over a minute ago, is no longer held
    assert limit.remembered() == 2


@pytest.mark.parametrize(("calls_per_minute", "pods"), [(0, 1), (-1, 1), (30, 0), (30, -2)])
def test_given_no_call_or_no_pod_when_the_limit_is_made_then_refused(calls_per_minute, pods):
    # Arrange, Act, Assert: a figure the chart could not have rendered stops the pod's start
    with pytest.raises(ValueError):
        DoorLimit(calls_per_minute, pods)


def test_given_many_calls_at_once_when_one_person_makes_them_then_exactly_the_pods_share_is_admitted():
    # Arrange: 64 calls at the same instant, from as many threads, a share of 10
    limit = DoorLimit(30, 3, clock=Clock())
    start = threading.Barrier(64)
    admitted = []

    def call():
        start.wait(30)
        admitted.append(limit.try_acquire("u-eric"))

    threads = [threading.Thread(target=call) for _ in range(64)]

    # Act
    for thread in threads:
        thread.start()
    for thread in threads:
        thread.join(30)

    # Assert
    assert admitted.count(True) == 10
